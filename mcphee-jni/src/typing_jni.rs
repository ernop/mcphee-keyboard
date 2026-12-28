use crate::{
    err_json, ffi_guard, get_engine, get_hunspell, new_jstring, read_jbytes, read_jstring,
};
use jni::objects::{JByteArray, JClass, JFloatArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use mcphee_core::bigrams::{BigramTable, FreqTable};
use mcphee_core::hunspell::HunspellDict;
use mcphee_core::spec::McPheeSpec;
use mcphee_core::style::{PersonalFormIndex, PersonalStyleBundle};
use mcphee_typing::geometry::{
    KeyGeometry, KeyGeometrySpec, SwipeCandidate, SwipePoint, TouchCalibrationProfile,
};
use mcphee_typing::lexicon::{
    for_each_indexed_word, parse_common_names, parse_word_list, places_in, LexiconFilter,
    LexiconWordTier, ListedWords, OneLetterWords, SwipeBigramTable, UserOverlay,
};
use mcphee_typing::meant_word::{
    GeneralWordInput, GeneralWords, MeantWordRule, Spread, TapPress, TouchChances,
};
use mcphee_typing::personal_model::{
    context_of_at_u16, extract_clean_tokens_with_surface, starts_sentence_chars,
    PersonalModelBuildBatch, PersonalTypingModel, PersonalTypingModelBuilder,
};
use mcphee_typing::swipe::{
    apply_shift_mode, build_alternatives, extract_previous_word, format_swipe_insertion,
    needs_leading_space, ScoringConfig, ShiftMode, SwipeDecoder,
};
use mcphee_typing::tap_suggester::{
    extract_active_word, extract_context_words, KeptWords, TapWordSuggester, TypedLetters,
    WordQuestion,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock, RwLock};

// =========================================================================
// SharedAssets (one parsed Hunspell + FreqTable + BigramTable + ListedWords + names)
// =========================================================================

pub(crate) struct SharedAssets {
    pub hunspell: Arc<HunspellDict>,
    pub freq: Arc<FreqTable>,
    pub bigrams: Arc<BigramTable>,
    pub listed: Arc<ListedWords>,
    pub common_names: Arc<Vec<String>>,
}

static NEXT_SHARED_ID: AtomicU64 = AtomicU64::new(1);
static NEXT_PERSONAL_ID: AtomicU64 = AtomicU64::new(1);
static NEXT_SWIPE_ID: AtomicU64 = AtomicU64::new(1);
static NEXT_TAP_ID: AtomicU64 = AtomicU64::new(1);

static SHARED_ASSETS: OnceLock<RwLock<HashMap<u64, Arc<SharedAssets>>>> = OnceLock::new();
static PERSONAL_MODELS: OnceLock<RwLock<HashMap<u64, Arc<PersonalTypingModel>>>> = OnceLock::new();
static SWIPE_DECODERS: OnceLock<RwLock<HashMap<u64, Arc<SwipeDecoder>>>> = OnceLock::new();
static TAP_SUGGESTERS: OnceLock<RwLock<HashMap<u64, Arc<TapWordSuggester>>>> = OnceLock::new();

fn shared_registry() -> &'static RwLock<HashMap<u64, Arc<SharedAssets>>> {
    SHARED_ASSETS.get_or_init(|| RwLock::new(HashMap::new()))
}

fn personal_registry() -> &'static RwLock<HashMap<u64, Arc<PersonalTypingModel>>> {
    PERSONAL_MODELS.get_or_init(|| RwLock::new(HashMap::new()))
}

fn swipe_registry() -> &'static RwLock<HashMap<u64, Arc<SwipeDecoder>>> {
    SWIPE_DECODERS.get_or_init(|| RwLock::new(HashMap::new()))
}

fn tap_registry() -> &'static RwLock<HashMap<u64, Arc<TapWordSuggester>>> {
    TAP_SUGGESTERS.get_or_init(|| RwLock::new(HashMap::new()))
}

fn insert_handle<T>(
    counter: &AtomicU64,
    registry: &RwLock<HashMap<u64, Arc<T>>>,
    kind: &str,
    value: T,
) -> Result<u64, String> {
    let id = counter.fetch_add(1, Ordering::Relaxed);
    if id == 0 || id > i64::MAX as u64 {
        return Err(format!("MCPHEE_JNI_HANDLE_OVERFLOW: {kind} handle space exhausted"));
    }
    let mut reg = registry
        .write()
        .map_err(|_| format!("MCPHEE_JNI_LOCK_POISONED: {kind} registry write lock poisoned"))?;
    reg.insert(id, Arc::new(value));
    Ok(id)
}

fn remove_handle<T>(registry: &RwLock<HashMap<u64, Arc<T>>>, handle: jlong) {
    if handle <= 0 {
        return;
    }
    let removed = registry
        .write()
        .ok()
        .and_then(|mut reg| reg.remove(&(handle as u64)));
    drop(removed);
}

fn get_handle<T>(
    registry: &RwLock<HashMap<u64, Arc<T>>>,
    kind: &str,
    handle: jlong,
) -> Result<Arc<T>, String> {
    if handle <= 0 {
        return Err(format!(
            "MCPHEE_JNI_INVALID_HANDLE: non-positive {kind} handle {handle}"
        ));
    }
    let reg = registry
        .read()
        .map_err(|_| format!("MCPHEE_JNI_LOCK_POISONED: {kind} registry read lock poisoned"))?;
    reg.get(&(handle as u64))
        .cloned()
        .ok_or_else(|| format!("MCPHEE_JNI_INVALID_HANDLE: unknown {kind} handle {handle}"))
}

fn read_opt_jstring(env: &mut JNIEnv, input: JString) -> Result<Option<String>, String> {
    if input.is_null() {
        return Ok(None);
    }
    read_jstring(env, input).map(Some)
}

fn read_jfloats(env: &JNIEnv, arr: JFloatArray) -> Result<Vec<f32>, String> {
    if arr.is_null() {
        return Err("MCPHEE_JNI_BAD_ARG: null float array".into());
    }
    let len = env
        .get_array_length(&arr)
        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: get_array_length failed: {e}"))?
        as usize;
    let mut out = vec![0.0f32; len];
    if len > 0 {
        env.get_float_array_region(&arr, 0, &mut out)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: get_float_array_region failed: {e}"))?;
    }
    Ok(out)
}

fn ok_json(val: Value) -> String {
    json!({ "ok": true, "result": val }).to_string()
}

fn parse_opt_geometry(geom_json: Option<&str>) -> Result<Option<Arc<KeyGeometry>>, String> {
    let Some(raw) = geom_json else {
        return Ok(None);
    };
    if raw.trim().is_empty() {
        return Ok(None);
    }
    let spec: KeyGeometrySpec = serde_json::from_str(raw)
        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: invalid KeyGeometrySpec: {e}"))?;
    let geom = KeyGeometry::from_spec(spec)
        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: KeyGeometry::from_spec failed: {e}"))?;
    Ok(Some(Arc::new(geom)))
}

fn parse_filter_from_handle(hunspell_handle: jlong) -> Result<LexiconFilter, String> {
    if hunspell_handle <= 0 {
        Ok(LexiconFilter::Unfiltered)
    } else {
        Ok(LexiconFilter::from_hunspell(get_hunspell(hunspell_handle)?))
    }
}

fn parse_utf8(bytes: &[u8], label: &str) -> Result<String, String> {
    std::str::from_utf8(bytes)
        .map(|s| s.to_string())
        .map_err(|e| format!("MCPHEE_JNI_BAD_UTF8 ({label}): {e}"))
}

// =========================================================================
// SharedAssets JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateSharedAssets<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    en30k_bytes: JByteArray<'local>,
    bigrams_bytes: JByteArray<'local>,
    names_bytes: JByteArray<'local>,
    hunspell_handle: jlong,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let en30k_raw = read_jbytes(env, en30k_bytes)?;
        let bigrams_raw = read_jbytes(env, bigrams_bytes)?;
        let names_raw = read_jbytes(env, names_bytes)?;
        let hunspell = get_hunspell(hunspell_handle)?;

        let en30k_text = parse_utf8(&en30k_raw, "en-30k.txt")?;
        let bigrams_text = parse_utf8(&bigrams_raw, "en-bigrams.txt")?;
        let names_text = parse_utf8(&names_raw, "common-names-en.txt")?;

        let freq = Arc::new(FreqTable::parse(&en30k_text));
        let bigrams = Arc::new(BigramTable::parse(&bigrams_text));
        let listed = Arc::new(ListedWords::from_freq_and_bigrams(&freq, &bigrams));
        let common_names = Arc::new(parse_common_names(&names_text));

        let assets = SharedAssets {
            hunspell,
            freq,
            bigrams,
            listed,
            common_names,
        };
        let id = insert_handle(&NEXT_SHARED_ID, shared_registry(), "shared_assets", assets)?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroySharedAssets<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_handle(shared_registry(), handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeEngineAttachSharedAssets<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    engine_handle: jlong,
    shared_handle: jlong,
) -> jboolean {
    ffi_guard(&mut env, JNI_FALSE, |_env| {
        let engine_arc = get_engine(engine_handle)?;
        let shared = get_handle(shared_registry(), "shared_assets", shared_handle)?;
        let mut engine = engine_arc
            .write()
            .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine write lock poisoned".to_string())?;
        engine.dict_2026 = Some(Arc::clone(&shared.hunspell));
        engine.set_freq(Arc::clone(&shared.freq));
        engine.set_bigrams(Arc::clone(&shared.bigrams));
        engine.load_names_slice(&shared.common_names);
        Ok(JNI_TRUE)
    })
}

// =========================================================================
// PersonalTypingModel JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateEmptyPersonalModel<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |_env| {
        let id = insert_handle(
            &NEXT_PERSONAL_ID,
            personal_registry(),
            "personal_model",
            PersonalTypingModel::empty(),
        )?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativePersonalModelCollectCandidates<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    batch_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let raw = read_jstring(env, batch_json)?;
        let batch: PersonalModelBuildBatch = serde_json::from_str(&raw)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: invalid batch JSON: {e}"))?;
        let mut builder = PersonalTypingModelBuilder::new();
        builder
            .apply_batch(batch)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: {e}"))?;
        let candidates = builder.flush_and_collect_candidate_words();
        let out = serde_json::to_string(&candidates)
            .map_err(|e| format!("MCPHEE_JNI_SERIALIZE_ERROR: {e}"))?;
        new_jstring(env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeBuildPersonalModel<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    batch_json: JString<'local>,
    verified_words_json: JString<'local>,
    suggester_handle: jlong,
    custom_json: JString<'local>,
    ignored_json: JString<'local>,
    contacts_json: JString<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let raw = read_jstring(env, batch_json)?;
        let verified_raw = read_opt_jstring(env, verified_words_json)?;
        let custom_raw = read_opt_jstring(env, custom_json)?;
        let ignored_raw = read_opt_jstring(env, ignored_json)?;
        let contacts_raw = read_opt_jstring(env, contacts_json)?;

        let batch: PersonalModelBuildBatch = serde_json::from_str(&raw)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: invalid batch JSON: {e}"))?;
        let mut builder = PersonalTypingModelBuilder::new();
        builder
            .apply_batch(batch)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: {e}"))?;

        let model = if suggester_handle > 0 {
            let sug = get_handle(tap_registry(), "tap_suggester", suggester_handle)?;
            if custom_raw.is_some() || ignored_raw.is_some() || contacts_raw.is_some() {
                let custom: Vec<String> = match custom_raw {
                    Some(s) => serde_json::from_str(&s)
                        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: custom JSON: {e}"))?,
                    None => Vec::new(),
                };
                let ignored: Vec<String> = match ignored_raw {
                    Some(s) => serde_json::from_str(&s)
                        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: ignored JSON: {e}"))?,
                    None => Vec::new(),
                };
                let contacts: Vec<String> = match contacts_raw {
                    Some(s) => serde_json::from_str(&s)
                        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: contacts JSON: {e}"))?,
                    None => Vec::new(),
                };
                let overlay = UserOverlay::new(&custom, &ignored, &contacts);
                builder.build(|w| sug.is_verified_word_with_overlay(w, &overlay))
            } else {
                builder.build(|w| sug.is_verified_word(w))
            }
        } else if let Some(vraw) = verified_raw {
            let set: HashSet<String> = serde_json::from_str(&vraw)
                .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: verified words JSON: {e}"))?;
            builder.build(|w| set.contains(w))
        } else {
            builder.build(|_| true)
        };

        let id = insert_handle(&NEXT_PERSONAL_ID, personal_registry(), "personal_model", model)?;
        Ok(id as jlong)
    })
}

/// Returns 0 if removing [removed_json] leaves the model unchanged (so Kotlin keeps `this`).
#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativePersonalModelWithout<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    removed_json: JString<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let model = get_handle(personal_registry(), "personal_model", handle)?;
        let raw = read_jstring(env, removed_json)?;
        let removed: HashSet<String> = serde_json::from_str(&raw)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: invalid removed JSON: {e}"))?;
        match model.without_if_changed(&removed) {
            None => Ok(0),
            Some(next) => {
                let id = insert_handle(
                    &NEXT_PERSONAL_ID,
                    personal_registry(),
                    "personal_model",
                    next,
                )?;
                Ok(id as jlong)
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyPersonalModel<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_handle(personal_registry(), handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativePersonalModelSummary<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let model = get_handle(personal_registry(), "personal_model", handle)?;
        let out = model.summary_json().to_string();
        new_jstring(env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativePersonalModelQuery<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    req_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let model = get_handle(personal_registry(), "personal_model", handle)?;
        let raw = read_jstring(env, req_json)?;
        let out = dispatch_personal_query(&model, &raw);
        new_jstring(env, &out)
    })
}

fn dispatch_personal_query(model: &PersonalTypingModel, req_json: &str) -> String {
    let val: Value = match serde_json::from_str(req_json) {
        Ok(v) => v,
        Err(e) => return err_json(&format!("Invalid personal query JSON: {e}")),
    };
    let cmd = val.get("cmd").and_then(Value::as_str).unwrap_or("");
    let args = val.get("args").unwrap_or(&Value::Null);
    match cmd {
        "uses" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.uses(w)))
        }
        "wordShare" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.word_share(w)))
        }
        "usesAfter" => {
            let p = args.get("previous").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.uses_after(p)))
        }
        "pairShare" => {
            let p = args.get("previous").and_then(Value::as_str).unwrap_or("");
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.pair_share(p, w)))
        }
        "displayForLearnedWord" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.display_for_learned_word(w)))
        }
        "usageBits" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            let rank = args.get("rank").and_then(Value::as_i64).unwrap_or(0) as i32;
            let least = args.get("leastUses").and_then(Value::as_i64).unwrap_or(0) as i32;
            ok_json(json!(model.usage_bits(w, rank, least)))
        }
        "bigramCount" => {
            let p = args.get("previous").and_then(Value::as_str).unwrap_or("");
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.bigram_count(p, w)))
        }
        "unigramBoostBits" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.unigram_boost_bits(w)))
        }
        "bigramBoostBits" => {
            let p = args.get("previous").and_then(Value::as_str);
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.bigram_boost_bits(p, w)))
        }
        "signedPairwisePreferenceBits" => {
            let a = args.get("cand").and_then(Value::as_str).unwrap_or("");
            let b = args.get("other").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.signed_pairwise_preference_bits(a, b)))
        }
        "topNextWords" => {
            let p = args.get("previous").and_then(Value::as_str);
            let limit = args.get("limit").and_then(Value::as_u64).unwrap_or(3) as usize;
            ok_json(json!(model.top_next_words(p, limit)))
        }
        "substitutionCostDiscount" => {
            let t = args
                .get("typed")
                .and_then(Value::as_str)
                .and_then(|s| s.bytes().next())
                .unwrap_or(0);
            let g = args
                .get("target")
                .and_then(Value::as_str)
                .and_then(|s| s.bytes().next())
                .unwrap_or(0);
            ok_json(json!(model.substitution_cost_discount(t, g)))
        }
        "verifiedCorrection" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(model.verified_correction(w)))
        }
        "words" => ok_json(json!(model.words)),
        _ => err_json(&format!("Unknown personal query command: {cmd}")),
    }
}

// =========================================================================
// SwipeDecoder JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateSwipeDecoderFromShared<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    shared_handle: jlong,
    geom_spec_json: JString<'local>,
    geom_tag: jlong,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let shared = get_handle(shared_registry(), "shared_assets", shared_handle)?;
        let geom_raw = read_opt_jstring(env, geom_spec_json)?;
        let filter = LexiconFilter::from_hunspell(Arc::clone(&shared.hunspell));
        let decoder =
            SwipeDecoder::from_parsed(Arc::clone(&shared.listed), &filter, &shared.common_names);
        if let Some(geom) = parse_opt_geometry(geom_raw.as_deref())? {
            decoder.update_layout_geometry_tagged(geom, geom_tag.max(0) as u64);
        }
        let id = insert_handle(&NEXT_SWIPE_ID, swipe_registry(), "swipe_decoder", decoder)?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateSwipeDecoderFromAssets<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    en30k_text: JString<'local>,
    bigrams_text: JString<'local>,
    hunspell_handle: jlong,
    common_names_text: JString<'local>,
    geom_spec_json: JString<'local>,
    geom_tag: jlong,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let en30k = read_jstring(env, en30k_text)?;
        let bigrams = read_jstring(env, bigrams_text)?;
        let names = read_opt_jstring(env, common_names_text)?.unwrap_or_default();
        let geom_raw = read_opt_jstring(env, geom_spec_json)?;
        let filter = parse_filter_from_handle(hunspell_handle)?;
        let decoder = SwipeDecoder::from_assets(&en30k, &bigrams, &filter, &names);
        if let Some(geom) = parse_opt_geometry(geom_raw.as_deref())? {
            decoder.update_layout_geometry_tagged(geom, geom_tag.max(0) as u64);
        }
        let id = insert_handle(&NEXT_SWIPE_ID, swipe_registry(), "swipe_decoder", decoder)?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroySwipeDecoder<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_handle(swipe_registry(), handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeSwipeDecode<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    points_xy: JFloatArray<'local>,
    previous_word: JString<'local>,
    max_results: jint,
    recent_context_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let decoder = get_handle(swipe_registry(), "swipe_decoder", handle)?;
        let flat = read_jfloats(env, points_xy)?;
        let prev = read_opt_jstring(env, previous_word)?;
        let ctx_raw = read_opt_jstring(env, recent_context_json)?;
        let mut points = Vec::with_capacity(flat.len() / 2);
        for pair in flat.chunks_exact(2) {
            points.push(SwipePoint {
                x: pair[0],
                y: pair[1],
            });
        }
        let recent_context: HashSet<String> = match ctx_raw {
            Some(s) if !s.is_empty() => serde_json::from_str(&s)
                .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: recentContext JSON: {e}"))?,
            _ => HashSet::new(),
        };
        let cands = decoder.decode(
            &points,
            prev.as_deref(),
            max_results.max(0) as usize,
            &recent_context,
        );
        let out = serde_json::to_string(&cands)
            .map_err(|e| format!("MCPHEE_JNI_SERIALIZE_ERROR: {e}"))?;
        new_jstring(env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeSwipeCommand<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    req_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let decoder = get_handle(swipe_registry(), "swipe_decoder", handle)?;
        let raw = read_jstring(env, req_json)?;
        let out = dispatch_swipe_cmd(&decoder, &raw);
        new_jstring(env, &out)
    })
}

fn dispatch_swipe_cmd(decoder: &SwipeDecoder, req_json: &str) -> String {
    let val: Value = match serde_json::from_str(req_json) {
        Ok(v) => v,
        Err(e) => return err_json(&format!("Invalid swipe cmd JSON: {e}")),
    };
    let cmd = val.get("cmd").and_then(Value::as_str).unwrap_or("");
    let args = val.get("args").unwrap_or(&Value::Null);
    match cmd {
        "counts" => ok_json(json!({
            "wordCount": decoder.word_count(),
            "bigramCount": decoder.bigram_count(),
            "customWordCount": decoder.custom_word_count(),
        })),
        "updateUserLists" => {
            let custom: Vec<String> = match args.get("customWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid customWords: {e}")),
                },
                None => Vec::new(),
            };
            let contacts: Vec<String> = match args.get("contactNames") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid contactNames: {e}")),
                },
                None => Vec::new(),
            };
            let ignored: Vec<String> = match args.get("ignoredWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid ignoredWords: {e}")),
                },
                None => Vec::new(),
            };
            decoder.update_user_lists(&custom, &contacts, &ignored);
            ok_json(Value::Null)
        }
        "updatePersonalModel" => {
            let mh = args.get("modelHandle").and_then(Value::as_i64).unwrap_or(0);
            let model = if mh <= 0 {
                Arc::new(PersonalTypingModel::empty())
            } else {
                match get_handle(personal_registry(), "personal_model", mh) {
                    Ok(m) => m,
                    Err(e) => return err_json(&e),
                }
            };
            decoder.update_personal_model(model);
            ok_json(Value::Null)
        }
        "updateLayoutGeometry" => {
            let spec: KeyGeometrySpec = match args.get("geomSpec") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(s) => s,
                    Err(e) => return err_json(&format!("Invalid geomSpec: {e}")),
                },
                None => return err_json("Missing geomSpec"),
            };
            let geom = match KeyGeometry::from_spec(spec) {
                Ok(g) => Arc::new(g),
                Err(e) => return err_json(&e),
            };
            let tag = args.get("tag").and_then(Value::as_u64).unwrap_or(0);
            decoder.update_layout_geometry_tagged(geom, tag);
            ok_json(Value::Null)
        }
        "updatePersonalFormIndex" => {
            let bundle: PersonalStyleBundle = match args.get("bundle") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(b) => b,
                    Err(e) => return err_json(&format!("Invalid bundle: {e}")),
                },
                None => PersonalStyleBundle::default(),
            };
            let idx = Arc::new(PersonalFormIndex::from_bundle(&bundle, &HashSet::new()));
            decoder.update_personal_form_index(idx);
            ok_json(Value::Null)
        }
        "updateScoringConfig" => {
            let cfg: ScoringConfig = match args.get("config") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(c) => c,
                    Err(e) => return err_json(&format!("Invalid config: {e}")),
                },
                None => return err_json("Missing config"),
            };
            decoder.update_scoring_config(cfg);
            ok_json(Value::Null)
        }
        "releaseTemplates" => {
            decoder.release_templates();
            ok_json(Value::Null)
        }
        "templateDiagnostics" => {
            let (base_gen, overlay_tag) = decoder.template_diagnostics();
            ok_json(json!({
                "baseGeneration": base_gen,
                "overlayTag": overlay_tag,
            }))
        }
        _ => err_json(&format!("Unknown swipe command: {cmd}")),
    }
}

// =========================================================================
// TapWordSuggester JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateTapSuggesterFromShared<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    shared_handle: jlong,
    rule_json: JString<'local>,
    web_list_text: JString<'local>,
    one_letter_text: JString<'local>,
    geom_spec_json: JString<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let shared = get_handle(shared_registry(), "shared_assets", shared_handle)?;
        let rule_raw = read_jstring(env, rule_json)?;
        let web_raw = read_opt_jstring(env, web_list_text)?.unwrap_or_default();
        let one_raw = read_opt_jstring(env, one_letter_text)?.unwrap_or_default();
        let geom_raw = read_opt_jstring(env, geom_spec_json)?;

        let rule = MeantWordRule::parse(&rule_raw)?;
        let web_list = parse_word_list(&web_raw);
        let one_letter = OneLetterWords::parse(&one_raw)?;
        let filter = LexiconFilter::from_hunspell(Arc::clone(&shared.hunspell));

        let geom = parse_opt_geometry(geom_raw.as_deref())?;
        let suggester = TapWordSuggester::from_parsed_with_geometry(
            Arc::clone(&shared.listed),
            filter,
            rule,
            &web_list,
            one_letter,
            &shared.common_names,
            geom,
        );
        let id = insert_handle(&NEXT_TAP_ID, tap_registry(), "tap_suggester", suggester)?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateTapSuggesterFromAssets<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    en30k_text: JString<'local>,
    bigrams_text: JString<'local>,
    hunspell_handle: jlong,
    rule_json: JString<'local>,
    common_names_text: JString<'local>,
    web_list_text: JString<'local>,
    one_letter_text: JString<'local>,
    geom_spec_json: JString<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |env| {
        let en30k = read_jstring(env, en30k_text)?;
        let bigrams = read_jstring(env, bigrams_text)?;
        let rule_raw = read_jstring(env, rule_json)?;
        let names = read_opt_jstring(env, common_names_text)?.unwrap_or_default();
        let web = read_opt_jstring(env, web_list_text)?.unwrap_or_default();
        let one = read_opt_jstring(env, one_letter_text)?.unwrap_or_default();
        let geom_raw = read_opt_jstring(env, geom_spec_json)?;

        let filter = parse_filter_from_handle(hunspell_handle)?;
        let rule = MeantWordRule::parse(&rule_raw)?;
        let geom = parse_opt_geometry(geom_raw.as_deref())?;
        let raw_words = parse_word_list(&en30k);
        let bigrams = SwipeBigramTable::parse(&bigrams);
        let common_names = if names.is_empty() {
            Vec::new()
        } else {
            parse_common_names(&names)
        };
        let web_list = parse_word_list(&web);
        let one_letter = OneLetterWords::parse(&one)?;
        let listed = Arc::new(ListedWords::new(raw_words, bigrams));
        let suggester = TapWordSuggester::from_parsed_with_geometry(
            listed,
            filter,
            rule,
            &web_list,
            one_letter,
            &common_names,
            geom,
        );
        let id = insert_handle(&NEXT_TAP_ID, tap_registry(), "tap_suggester", suggester)?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyTapSuggester<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_handle(tap_registry(), handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeTapCommand<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    req_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let sug = get_handle(tap_registry(), "tap_suggester", handle)?;
        let raw = read_jstring(env, req_json)?;
        let out = dispatch_tap_cmd(&sug, &raw);
        new_jstring(env, &out)
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct WordQuestionDto {
    word: String,
    #[serde(default)]
    previous: String,
    #[serde(default)]
    is_letter_here: bool,
    #[serde(default)]
    presses: Vec<TapPress>,
    #[serde(default = "default_true")]
    may_change: bool,
    #[serde(default)]
    letters_follow: bool,
    #[serde(default)]
    kept: bool,
    #[serde(default)]
    automatic_capitals: bool,
    #[serde(default = "default_true")]
    expands_shorthands: bool,
    #[serde(default = "default_profile")]
    profile: String,
    #[serde(default)]
    forms_bundle: Option<PersonalStyleBundle>,
}

fn default_true() -> bool {
    true
}

fn default_profile() -> String {
    "standard".to_string()
}

impl WordQuestionDto {
    fn into_question(self, sug: &TapWordSuggester) -> WordQuestion {
        let forms = match self.forms_bundle {
            Some(bundle) => Arc::new(PersonalFormIndex::from_bundle(&bundle, &HashSet::new())),
            None => sug.current_personal_form_index(),
        };
        WordQuestion {
            word: self.word,
            previous: self.previous,
            is_letter_here: self.is_letter_here,
            presses: self.presses,
            may_change: self.may_change,
            letters_follow: self.letters_follow,
            kept: self.kept,
            automatic_capitals: self.automatic_capitals,
            expands_shorthands: self.expands_shorthands,
            profile: self.profile,
            forms,
        }
    }
}

fn dispatch_tap_cmd(sug: &TapWordSuggester, req_json: &str) -> String {
    let val: Value = match serde_json::from_str(req_json) {
        Ok(v) => v,
        Err(e) => return err_json(&format!("Invalid tap cmd JSON: {e}")),
    };
    let cmd = val.get("cmd").and_then(Value::as_str).unwrap_or("");
    let args = val.get("args").unwrap_or(&Value::Null);
    match cmd {
        "updateTouchCalibration" => {
            let profile: TouchCalibrationProfile = match args.get("profile") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(p) => p,
                    Err(e) => return err_json(&format!("Invalid touch profile: {e}")),
                },
                None => TouchCalibrationProfile::default(),
            };
            sug.update_touch_calibration(profile);
            ok_json(Value::Null)
        }
        "updateLayoutGeometry" => {
            let spec: KeyGeometrySpec = match args.get("geomSpec") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(s) => s,
                    Err(e) => return err_json(&format!("Invalid geomSpec: {e}")),
                },
                None => return err_json("Missing geomSpec"),
            };
            let geom = match KeyGeometry::from_spec(spec) {
                Ok(g) => Arc::new(g),
                Err(e) => return err_json(&e),
            };
            let profile: Option<TouchCalibrationProfile> = match args.get("touchProfile") {
                None | Some(Value::Null) => None,
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(p) => Some(p),
                    Err(e) => return err_json(&format!("Invalid touchProfile: {e}")),
                },
            };
            sug.update_layout_geometry(geom, profile);
            ok_json(Value::Null)
        }
        "updatePersonalModel" => {
            let mh = args.get("modelHandle").and_then(Value::as_i64).unwrap_or(0);
            let model = if mh <= 0 {
                Arc::new(PersonalTypingModel::empty())
            } else {
                match get_handle(personal_registry(), "personal_model", mh) {
                    Ok(m) => m,
                    Err(e) => return err_json(&e),
                }
            };
            sug.update_personal_model(model);
            ok_json(Value::Null)
        }
        "updateUserLists" => {
            let custom: Vec<String> = match args.get("customWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid customWords: {e}")),
                },
                None => Vec::new(),
            };
            let ignored: Vec<String> = match args.get("ignoredWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid ignoredWords: {e}")),
                },
                None => Vec::new(),
            };
            let contacts: Vec<String> = match args.get("contactNames") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid contactNames: {e}")),
                },
                None => Vec::new(),
            };
            sug.update_user_lists(&custom, &ignored, &contacts);
            ok_json(Value::Null)
        }
        "updatePersonalFormIndex" => {
            let bundle: PersonalStyleBundle = match args.get("bundle") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(b) => b,
                    Err(e) => return err_json(&format!("Invalid bundle: {e}")),
                },
                None => PersonalStyleBundle::default(),
            };
            let idx = Arc::new(PersonalFormIndex::from_bundle(&bundle, &HashSet::new()));
            sug.update_personal_form_index(idx);
            ok_json(Value::Null)
        }
        "decide" => {
            let q_dto: WordQuestionDto = match args.get("question") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(q) => q,
                    Err(e) => return err_json(&format!("Invalid question: {e}")),
                },
                None => return err_json("Missing question"),
            };
            let seen: HashSet<String> = match args.get("seenWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(s) => s,
                    Err(e) => return err_json(&format!("Invalid seenWords: {e}")),
                },
                None => HashSet::new(),
            };
            let max_results = args.get("maxResults").and_then(Value::as_u64).unwrap_or(4) as usize;
            let want_readings = args
                .get("wantReadings")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let include_row = args
                .get("includeRow")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let question = q_dto.into_question(sug);
            let decision = sug.decide(&question, &seen, max_results, include_row, want_readings);
            match serde_json::to_value(&decision) {
                Ok(v) => ok_json(v),
                Err(e) => err_json(&format!("Serialize decision failed: {e}")),
            }
        }
        "read" => {
            let q_dto: WordQuestionDto = match args.get("question") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(q) => q,
                    Err(e) => return err_json(&format!("Invalid question: {e}")),
                },
                None => return err_json("Missing question"),
            };
            let kept_list: Vec<String> = match args.get("keptWords") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(k) => k,
                    Err(e) => return err_json(&format!("Invalid keptWords: {e}")),
                },
                None => Vec::new(),
            };
            let may_change_earlier = args
                .get("mayChangeEarlier")
                .and_then(Value::as_bool)
                .unwrap_or(true);
            let question = q_dto.into_question(sug);
            let kept = KeptWords::from_words(kept_list);
            let res = sug.read(&question, &kept, may_change_earlier);
            ok_json(json!(res))
        }
        "predictNextWords" => {
            let prev = args.get("previousWord").and_then(Value::as_str);
            let max_results = args.get("maxResults").and_then(Value::as_u64).unwrap_or(3) as usize;
            ok_json(json!(sug.predict_next_words(prev, max_results)))
        }
        "suggestCrossSpaceMerge" => {
            let prev = args.get("previousWord").and_then(Value::as_str);
            let curr = args.get("currentWord").and_then(Value::as_str);
            ok_json(json!(sug.suggest_cross_space_merge(prev, curr)))
        }
        "isVerifiedWord" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            if args.get("customWords").is_some()
                || args.get("ignoredWords").is_some()
                || args.get("contactNames").is_some()
            {
                let custom: Vec<String> = args
                    .get("customWords")
                    .and_then(|v| serde_json::from_value(v.clone()).ok())
                    .unwrap_or_default();
                let ignored: Vec<String> = args
                    .get("ignoredWords")
                    .and_then(|v| serde_json::from_value(v.clone()).ok())
                    .unwrap_or_default();
                let contacts: Vec<String> = args
                    .get("contactNames")
                    .and_then(|v| serde_json::from_value(v.clone()).ok())
                    .unwrap_or_default();
                let overlay = UserOverlay::new(&custom, &ignored, &contacts);
                ok_json(json!(sug.is_verified_word_with_overlay(w, &overlay)))
            } else {
                ok_json(json!(sug.is_verified_word(w)))
            }
        }
        "isKnownWord" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(sug.is_known_word(w)))
        }
        "isCommonWord" => {
            let w = args.get("lower").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(sug.is_common_word(w)))
        }
        "dictionaryFormOf" => {
            let w = args.get("lower").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(sug.dictionary_form_of(w)))
        }
        "isUndecidedWord" => {
            let raw = args.get("rawWord").and_then(Value::as_str).unwrap_or("");
            let presses: Vec<TapPress> = match args.get("presses") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(p) => p,
                    Err(e) => return err_json(&format!("Invalid presses: {e}")),
                },
                None => Vec::new(),
            };
            let letters_follow = args
                .get("lettersFollow")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let offered: Vec<String> = args
                .get("offered")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();
            ok_json(json!(sug.is_undecided_word(
                raw,
                &presses,
                letters_follow,
                &offered
            )))
        }
        "isInitial" => {
            let q_dto: WordQuestionDto = match args.get("question") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(q) => q,
                    Err(e) => return err_json(&format!("Invalid question: {e}")),
                },
                None => return err_json("Missing question"),
            };
            let question = q_dto.into_question(sug);
            ok_json(json!(sug.is_initial(&question)))
        }
        "oddsEstimates" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            let before = args.get("textBefore").and_then(Value::as_str).unwrap_or("");
            let est = sug.odds_estimates(w, before);
            ok_json(json!(est))
        }
        "calibratedKeyCenter" => {
            let ch = args
                .get("ch")
                .and_then(Value::as_str)
                .and_then(|s| s.bytes().next())
                .unwrap_or(b'a');
            let pt = sug.calibrated_key_center(ch);
            ok_json(json!({ "x": pt.x, "y": pt.y }))
        }
        "goesOnFromWord" => {
            let w = args.get("word").and_then(Value::as_str).unwrap_or("");
            let q_dto: WordQuestionDto = match args.get("question") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(q) => q,
                    Err(e) => return err_json(&format!("Invalid question: {e}")),
                },
                None => return err_json("Missing question"),
            };
            let question = q_dto.into_question(sug);
            ok_json(json!(sug.goes_on_from_word(w, &question)))
        }
        "generalKnownStats" => {
            let known = sug.general_known_words();
            let unverified: Vec<&str> = known
                .iter()
                .filter(|w| !sug.is_verified_word(w))
                .map(String::as_str)
                .collect();
            ok_json(json!({
                "count": known.len(),
                "unverified": unverified,
            }))
        }
        _ => err_json(&format!("Unknown tap command: {cmd}")),
    }
}

// =========================================================================
// Stateless Typing Utilities JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeTypingUtil<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    req_json: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let raw = read_jstring(env, req_json)?;
        let out = dispatch_typing_util(&raw);
        new_jstring(env, &out)
    })
}

fn parse_shift_mode(s: &str) -> ShiftMode {
    match s {
        "SHIFTED" => ShiftMode::Shifted,
        "CAPS_LOCK" => ShiftMode::CapsLock,
        _ => ShiftMode::Off,
    }
}

fn dispatch_typing_util(req_json: &str) -> String {
    let val: Value = match serde_json::from_str(req_json) {
        Ok(v) => v,
        Err(e) => return err_json(&format!("Invalid typing util JSON: {e}")),
    };
    let cmd = val.get("cmd").and_then(Value::as_str).unwrap_or("");
    let args = val.get("args").unwrap_or(&Value::Null);
    match cmd {
        "placesIn" => {
            let from: Vec<String> = match args.get("from") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid from: {e}")),
                },
                None => Vec::new(),
            };
            let to: Vec<String> = match args.get("to") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(x) => x,
                    Err(e) => return err_json(&format!("Invalid to: {e}")),
                },
                None => Vec::new(),
            };
            ok_json(json!(places_in(&from, &to)))
        }
        "contextOf" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            let at_u16 = args
                .get("at")
                .and_then(Value::as_u64)
                .map(|v| v as usize)
                .unwrap_or_else(|| text.encode_utf16().count());
            ok_json(json!(context_of_at_u16(text, at_u16)))
        }
        "startsSentence" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            let start_u16 = args.get("start").and_then(Value::as_u64).unwrap_or(0) as usize;
            let mut chars = Vec::with_capacity(text.len());
            let mut u16_pos = 0usize;
            let mut char_idx = 0usize;
            let mut found = false;
            for ch in text.chars() {
                if !found && u16_pos >= start_u16 {
                    char_idx = chars.len();
                    found = true;
                }
                chars.push(ch);
                u16_pos += ch.len_utf16();
            }
            if !found {
                char_idx = chars.len();
            }
            ok_json(json!(starts_sentence_chars(&chars, char_idx)))
        }
        "extractCleanTokensWithSurface" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            let tokens = extract_clean_tokens_with_surface(text, McPheeSpec::default_spec());
            let arr: Vec<Value> = tokens
                .into_iter()
                .map(|t| {
                    json!({
                        "lower": t.lower,
                        "surface": t.surface,
                        "sentenceStart": t.sentence_start,
                        "previous": t.previous,
                        "whole": t.whole,
                    })
                })
                .collect();
            ok_json(Value::Array(arr))
        }
        "swipeNeedsLeadingSpace" => {
            let before = args.get("textBefore").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(needs_leading_space(before)))
        }
        "swipeApplyShiftMode" => {
            let word = args.get("word").and_then(Value::as_str).unwrap_or("");
            let mode = parse_shift_mode(args.get("shiftMode").and_then(Value::as_str).unwrap_or("OFF"));
            ok_json(json!(apply_shift_mode(word, mode)))
        }
        "swipeExtractPreviousWord" => {
            let before = args.get("textBefore").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(extract_previous_word(before)))
        }
        "swipeFormatInsertion" => {
            let word = args.get("word").and_then(Value::as_str).unwrap_or("");
            let before = args.get("textBefore").and_then(Value::as_str).unwrap_or("");
            let mode = parse_shift_mode(args.get("shiftMode").and_then(Value::as_str).unwrap_or("OFF"));
            let ins = format_swipe_insertion(word, before, mode);
            ok_json(json!({
                "committedWord": ins.committed_word,
                "fullText": ins.full_text,
                "hadLeadingSpace": ins.had_leading_space,
            }))
        }
        "swipeBuildAlternatives" => {
            let cands: Vec<SwipeCandidate> = match args.get("candidates") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(c) => c,
                    Err(e) => return err_json(&format!("Invalid candidates: {e}")),
                },
                None => Vec::new(),
            };
            let chosen = args.get("chosenWord").and_then(Value::as_str).unwrap_or("");
            let mode = parse_shift_mode(args.get("shiftMode").and_then(Value::as_str).unwrap_or("OFF"));
            let max_alts = args
                .get("maxAlternatives")
                .and_then(Value::as_u64)
                .unwrap_or(4) as usize;
            ok_json(json!(build_alternatives(&cands, chosen, mode, max_alts)))
        }
        "extractActiveWord" => {
            let before = args.get("before").and_then(Value::as_str).unwrap_or("");
            let after = args.get("after").and_then(Value::as_str).unwrap_or("");
            let bundle: PersonalStyleBundle = match args.get("bundle") {
                None | Some(Value::Null) => PersonalStyleBundle::default(),
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(b) => b,
                    Err(e) => return err_json(&format!("Invalid bundle: {e}")),
                },
            };
            let idx = PersonalFormIndex::from_bundle(&bundle, &HashSet::new());
            ok_json(json!(extract_active_word(before, after, &idx)))
        }
        "extractContextWords" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            ok_json(json!(extract_context_words(text)))
        }
        "osaDistanceMax2" => {
            let a = args.get("a").and_then(Value::as_str).unwrap_or("");
            let b = args.get("b").and_then(Value::as_str).unwrap_or("");
            let dist = mcphee_core::text::osa_distance_max2_bytes(a.as_bytes(), b.as_bytes()) as i32;
            ok_json(json!(dist))
        }
        "validateMeantWordRule" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            match MeantWordRule::parse(text) {
                Ok(rule) => ok_json(json!({ "version": rule.version })),
                Err(e) => err_json(&e),
            }
        }
        "validateOneLetterWords" => {
            let text = args.get("text").and_then(Value::as_str).unwrap_or("");
            match OneLetterWords::parse(text) {
                Ok(parsed) => {
                    let words: HashMap<String, String> = parsed
                        .words
                        .into_iter()
                        .map(|(k, v)| ((k as char).to_string(), v))
                        .collect();
                    let mut never: Vec<String> = parsed
                        .never
                        .into_iter()
                        .map(|c| (c as char).to_string())
                        .collect();
                    never.sort_unstable();
                    ok_json(json!({ "words": words, "never": never }))
                }
                Err(e) => err_json(&e),
            }
        }
        "typedLettersCheck" => {
            let spec: KeyGeometrySpec = match args.get("geomSpec") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(s) => s,
                    Err(e) => return err_json(&format!("Invalid geomSpec: {e}")),
                },
                None => return err_json("Missing geomSpec"),
            };
            let geom = match KeyGeometry::from_spec(spec) {
                Ok(g) => Arc::new(g),
                Err(e) => return err_json(&e),
            };
            let letters_follow = args
                .get("lettersFollow")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            if let Some(words_val) = args.get("words") {
                let words: Vec<String> = match serde_json::from_value(words_val.clone()) {
                    Ok(w) => w,
                    Err(e) => return err_json(&format!("Invalid words: {e}")),
                };
                let flags: Vec<bool> = words
                    .iter()
                    .map(|w| TypedLetters::of(w, &[], Arc::clone(&geom), letters_follow).has_open)
                    .collect();
                return ok_json(json!({ "hasOpen": flags }));
            }
            let word = args.get("word").and_then(Value::as_str).unwrap_or("");
            let presses: Vec<TapPress> = match args.get("presses") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(p) => p,
                    Err(e) => return err_json(&format!("Invalid presses: {e}")),
                },
                None => Vec::new(),
            };
            let tl = TypedLetters::of(word, &presses, geom, letters_follow);
            let reads_result = args
                .get("readsWord")
                .and_then(Value::as_str)
                .map(|w| tl.reads(w, word, 0));
            let keeps_result = args.get("keepsChosenWord").and_then(Value::as_str).map(|w| {
                let comp = args
                    .get("completion")
                    .and_then(Value::as_bool)
                    .unwrap_or(false);
                tl.keeps_chosen(w, word, comp)
            });
            ok_json(json!({
                "hasOpen": tl.has_open,
                "hasChosen": tl.has_chosen,
                "isSpelledOut": tl.is_spelled_out,
                "reads": reads_result,
                "keepsChosen": keeps_result,
            }))
        }
        "touchChancesEval" => {
            let spec: KeyGeometrySpec = match args.get("geomSpec") {
                Some(v) => match serde_json::from_value(v.clone()) {
                    Ok(s) => s,
                    Err(e) => return err_json(&format!("Invalid geomSpec: {e}")),
                },
                None => return err_json("Missing geomSpec"),
            };
            let geom = match KeyGeometry::from_spec(spec) {
                Ok(g) => Arc::new(g),
                Err(e) => return err_json(&e),
            };
            let spread = Spread {
                x: args.get("spreadX").and_then(Value::as_f64).unwrap_or(0.0265) as f32,
                y: args.get("spreadY").and_then(Value::as_f64).unwrap_or(0.1533) as f32,
            };
            let stray = args
                .get("strayPresses")
                .and_then(Value::as_f64)
                .unwrap_or(0.005) as f32;
            let mut kx = geom.key_x;
            let mut ky = geom.key_y;
            if let Some(ax) = args
                .get("aimX")
                .and_then(|v| serde_json::from_value::<Vec<f32>>(v.clone()).ok())
            {
                if ax.len() == 26 {
                    kx.copy_from_slice(&ax);
                }
            }
            if let Some(ay) = args
                .get("aimY")
                .and_then(|v| serde_json::from_value::<Vec<f32>>(v.clone()).ok())
            {
                if ay.len() == 26 {
                    ky.copy_from_slice(&ay);
                }
            }
            let tc = TouchChances::new(geom, kx, ky, spread, stray);
            let points: Vec<SwipePoint> = args
                .get("points")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();
            let keys: Vec<String> = args
                .get("keys")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();
            let mut pt_out = Vec::with_capacity(points.len());
            for pt in points {
                let mut buf = [0.0f32; 26];
                tc.of_point(pt, &mut buf, 0);
                pt_out.push(buf.to_vec());
            }
            let mut key_out = Vec::with_capacity(keys.len());
            for k in keys {
                let b = k.bytes().next().unwrap_or(b'a');
                let mut buf = [0.0f32; 26];
                tc.of_key(b, &mut buf, 0);
                key_out.push(buf.to_vec());
            }
            ok_json(json!({ "points": pt_out, "keys": key_out }))
        }
        "generalLetterShares" => {
            let en30k = args.get("en30kText").and_then(Value::as_str).unwrap_or("");
            let words = parse_word_list(en30k);
            let inputs: Vec<GeneralWordInput> = words
                .iter()
                .enumerate()
                .map(|(i, w)| GeneralWordInput {
                    text: w.clone(),
                    rank: i as i32,
                    list_id: i as i32,
                    may_be_written: true,
                })
                .collect();
            let general = GeneralWords::new(inputs, Vec::new(), Vec::new(), HashSet::new());
            let mut counted = [0.0f64; 26];
            for w in &words {
                let share = general.share(general.place_of(w)) as f64;
                for b in w.bytes() {
                    if b.is_ascii_lowercase() {
                        counted[(b - b'a') as usize] += share;
                    }
                }
            }
            let all: f64 = counted.iter().sum();
            let shares: Vec<f64> = counted
                .iter()
                .map(|&c| if all > 0.0 { c / all } else { 0.0 })
                .collect();
            ok_json(json!(shares))
        }
        "bigramStats" => {
            let text = args.get("bigramsText").and_then(Value::as_str).unwrap_or("");
            let pairs: Vec<[i32; 2]> = args
                .get("pairs")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();
            let table = SwipeBigramTable::parse(text);
            let lookups: Vec<i32> = pairs
                .into_iter()
                .map(|[a, b]| table.lookup_half_bits(a, b))
                .collect();
            ok_json(json!({ "size": table.size, "lookups": lookups }))
        }
        "lexiconClassify" => {
            let hh = args
                .get("hunspellHandle")
                .and_then(Value::as_i64)
                .unwrap_or(0);
            let filter = match parse_filter_from_handle(hh) {
                Ok(f) => f,
                Err(e) => return err_json(&e),
            };
            let words: Vec<String> = args
                .get("words")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();
            let tiers: Vec<&str> = words
                .iter()
                .map(|w| match filter.classify(w) {
                    LexiconWordTier::Standard => "STANDARD",
                    LexiconWordTier::ProperNoun => "PROPER_NOUN",
                    LexiconWordTier::NoSuggest => "NO_SUGGEST",
                    LexiconWordTier::Rejected => "REJECTED",
                })
                .collect();
            ok_json(json!(tiers))
        }
        "lexiconExtensions" => {
            let hh = args
                .get("hunspellHandle")
                .and_then(Value::as_i64)
                .unwrap_or(0);
            let filter = match parse_filter_from_handle(hh) {
                Ok(f) => f,
                Err(e) => return err_json(&e),
            };
            let max_len = args.get("maxLen").and_then(Value::as_u64).unwrap_or(4) as usize;
            let include_long_lower = args
                .get("includeLongLower")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let mut out = Vec::new();
            filter.for_each_extension(max_len, include_long_lower, |key, disp| {
                out.push(json!([key, disp]));
            });
            ok_json(Value::Array(out))
        }
        "lexiconIndexedWords" => {
            let hh = args
                .get("hunspellHandle")
                .and_then(Value::as_i64)
                .unwrap_or(0);
            let filter = match parse_filter_from_handle(hh) {
                Ok(f) => f,
                Err(e) => return err_json(&e),
            };
            let en30k = args.get("en30kText").and_then(Value::as_str).unwrap_or("");
            let names_text = args
                .get("commonNamesText")
                .and_then(Value::as_str)
                .unwrap_or("");
            let max_len = args.get("maxLen").and_then(Value::as_u64).unwrap_or(20) as usize;
            let include_long_lower = args
                .get("includeLongLower")
                .and_then(Value::as_bool)
                .unwrap_or(true);
            let listed = ListedWords::new(parse_word_list(en30k), SwipeBigramTable::empty());
            let names = parse_common_names(names_text);
            let mut out = Vec::new();
            for_each_indexed_word(&filter, &listed, &names, max_len, include_long_lower, |w| {
                out.push(json!({
                    "lower": w.lower,
                    "display": w.display,
                    "rank": w.rank,
                    "exactOnly": w.exact_only,
                    "ambiguous": w.ambiguous,
                }));
            });
            ok_json(Value::Array(out))
        }
        _ => err_json(&format!("Unknown typing util command: {cmd}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{insert_engine, insert_hunspell, remove_engine, remove_hunspell};
    use mcphee_core::McPheeEngine;

    #[test]
    fn shared_assets_attach_and_drive_both_engines_without_duplication() {
        let dict = HunspellDict::parse("test", "SET UTF-8\n", "3\nthe\nworld\nhello\n").unwrap();
        let hh = insert_hunspell(dict).unwrap() as jlong;
        let hunspell = get_hunspell(hh).unwrap();

        let freq = Arc::new(FreqTable::parse("the\nworld\nhello\n"));
        let bigrams = Arc::new(BigramTable::parse("0 1:4\n"));
        let listed = Arc::new(ListedWords::from_freq_and_bigrams(&freq, &bigrams));
        let common_names = Arc::new(Vec::new());
        let shared = SharedAssets {
            hunspell: Arc::clone(&hunspell),
            freq: Arc::clone(&freq),
            bigrams: Arc::clone(&bigrams),
            listed: Arc::clone(&listed),
            common_names: Arc::clone(&common_names),
        };
        let sh = insert_handle(&NEXT_SHARED_ID, shared_registry(), "shared_assets", shared).unwrap()
            as jlong;

        let eh = insert_engine(McPheeEngine::new()).unwrap() as jlong;
        {
            let engine_arc = get_engine(eh).unwrap();
            let shared_arc = get_handle(shared_registry(), "shared_assets", sh).unwrap();
            let mut eng = engine_arc.write().unwrap();
            eng.dict_2026 = Some(Arc::clone(&shared_arc.hunspell));
            eng.set_freq(Arc::clone(&shared_arc.freq));
            eng.set_bigrams(Arc::clone(&shared_arc.bigrams));
            eng.load_names_slice(&shared_arc.common_names);
            assert!(Arc::ptr_eq(eng.dict_2026.as_ref().unwrap(), &hunspell));
        }

        let filter = LexiconFilter::from_hunspell(Arc::clone(&hunspell));
        let decoder = SwipeDecoder::from_parsed(Arc::clone(&listed), &filter, &common_names);
        assert!(decoder.word_count() >= 3);
        let counts_raw = dispatch_swipe_cmd(&decoder, r#"{"cmd":"counts","args":{}}"#);
        let counts_val: Value = serde_json::from_str(&counts_raw).unwrap();
        assert_eq!(counts_val["ok"], true);
        assert!(counts_val["result"]["wordCount"].as_u64().unwrap() >= 3);

        remove_engine(eh);
        remove_handle(shared_registry(), sh);
        remove_hunspell(hh);
    }

    #[test]
    fn typing_util_places_in_and_context_of_roundtrip() {
        let res = dispatch_typing_util(
            r#"{"cmd":"placesIn","args":{"from":["one","two","three"],"to":["one","too","three"]}}"#,
        );
        let v: Value = serde_json::from_str(&res).unwrap();
        assert_eq!(v["ok"], true);
        assert_eq!(v["result"], json!([0, -1, 2]));

        let ctx = dispatch_typing_util(r#"{"cmd":"contextOf","args":{"text":"The red, "}}"#);
        let cv: Value = serde_json::from_str(&ctx).unwrap();
        assert_eq!(cv["ok"], true);
        assert_eq!(cv["result"], json!(","));
    }
}

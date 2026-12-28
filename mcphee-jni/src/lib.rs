use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use mcphee_core::api::{dispatch_json, dispatch_stateless_json, load_text_asset};
use mcphee_core::harper;
use mcphee_core::hunspell::HunspellDict;
use mcphee_core::McPheeEngine;
use std::sync::{Arc, Mutex};

/// Deterministic SHA-256 marker over `mcphee-jni/` + `mcphee/core/` + `mcphee/spec/`.
/// Embedded in the `.so` binary so `HarperLibraryTest` verifies both host x86_64 and
/// Android arm64-v8a libraries match the exact checked-in Rust and spec sources.
#[no_mangle]
#[used]
pub static MCPHEE_JNI_SOURCE_MARKER: &[u8] =
    concat!("MCPHEE_JNI_SHA256=", env!("MCPHEE_JNI_SOURCE_SHA256"), "\0").as_bytes();

static ENGINES: Mutex<Vec<Option<Arc<Mutex<McPheeEngine>>>>> = Mutex::new(Vec::new());
static HUNSPELLS: Mutex<Vec<Option<Arc<HunspellDict>>>> = Mutex::new(Vec::new());

fn new_jstring(env: &JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn read_jstring(env: &mut JNIEnv, input: JString) -> Result<String, String> {
    env.get_string(&input)
        .map(|s| s.into())
        .map_err(|e| format!("JNI get_string failed: {e}"))
}

fn read_jbytes(env: &JNIEnv, arr: JByteArray) -> Result<Vec<u8>, String> {
    env.convert_byte_array(arr)
        .map_err(|e| format!("JNI convert_byte_array failed: {e}"))
}

fn get_engine(handle: jlong) -> Option<Arc<Mutex<McPheeEngine>>> {
    if handle <= 0 {
        return None;
    }
    let idx = (handle - 1) as usize;
    let reg = ENGINES.lock().unwrap_or_else(|e| e.into_inner());
    reg.get(idx).and_then(|slot| slot.as_ref().cloned())
}

fn get_hunspell(handle: jlong) -> Option<Arc<HunspellDict>> {
    if handle <= 0 {
        return None;
    }
    let idx = (handle - 1) as usize;
    let reg = HUNSPELLS.lock().unwrap_or_else(|e| e.into_inner());
    reg.get(idx).and_then(|slot| slot.as_ref().cloned())
}

fn err_json(msg: &str) -> String {
    serde_json::json!({ "ok": false, "error": msg }).to_string()
}

// ---------- Build digest ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeBuildDigest<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let raw = std::str::from_utf8(MCPHEE_JNI_SOURCE_MARKER).unwrap_or("");
    let digest = raw
        .trim_end_matches('\0')
        .strip_prefix("MCPHEE_JNI_SHA256=")
        .unwrap_or(raw);
    new_jstring(&env, digest)
}

// ---------- Engine lifecycle & dispatch ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateEngine<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    let engine = Arc::new(Mutex::new(McPheeEngine::new()));
    let mut reg = ENGINES.lock().unwrap_or_else(|e| e.into_inner());
    for (i, slot) in reg.iter_mut().enumerate() {
        if slot.is_none() {
            *slot = Some(engine);
            return (i + 1) as jlong;
        }
    }
    reg.push(Some(engine));
    reg.len() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyEngine<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle <= 0 {
        return;
    }
    let idx = (handle - 1) as usize;
    let mut reg = ENGINES.lock().unwrap_or_else(|e| e.into_inner());
    if idx < reg.len() {
        reg[idx] = None;
    }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeEngineAttachHunspell<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    engine_handle: jlong,
    is_2026: jboolean,
    dict_handle: jlong,
) -> jboolean {
    let Some(engine_arc) = get_engine(engine_handle) else {
        return JNI_FALSE;
    };
    let Some(dict_arc) = get_hunspell(dict_handle) else {
        return JNI_FALSE;
    };
    let mut engine = engine_arc.lock().unwrap_or_else(|e| e.into_inner());
    if is_2026 != JNI_FALSE {
        engine.dict_2026 = Some(dict_arc);
    } else {
        engine.primary_dict = Some(dict_arc);
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeLoadAsset<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    engine_handle: jlong,
    kind: JString<'local>,
    data: JByteArray<'local>,
) -> jstring {
    let kind_str = match read_jstring(&mut env, kind) {
        Ok(s) => s,
        Err(e) => return new_jstring(&env, &err_json(&e)),
    };
    let bytes = match read_jbytes(&env, data) {
        Ok(b) => b,
        Err(e) => return new_jstring(&env, &err_json(&e)),
    };
    let Some(engine_arc) = get_engine(engine_handle) else {
        return new_jstring(&env, &err_json("Invalid McPhee engine handle"));
    };
    let mut engine = engine_arc.lock().unwrap_or_else(|e| e.into_inner());
    let resp = match load_text_asset(&mut engine, &kind_str, &bytes) {
        Ok(val) => serde_json::json!({ "ok": true, "result": val }).to_string(),
        Err(e) => err_json(&e),
    };
    new_jstring(&env, &resp)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDispatch<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    engine_handle: jlong,
    req_json: JString<'local>,
) -> jstring {
    let req = match read_jstring(&mut env, req_json) {
        Ok(s) => s,
        Err(e) => return new_jstring(&env, &err_json(&e)),
    };
    if engine_handle == 0 {
        let out = dispatch_stateless_json(&req);
        return new_jstring(&env, &out);
    }
    let Some(engine_arc) = get_engine(engine_handle) else {
        return new_jstring(&env, &err_json("Invalid McPhee engine handle"));
    };
    let mut engine = engine_arc.lock().unwrap_or_else(|e| e.into_inner());
    let out = dispatch_json(&mut engine, &req);
    new_jstring(&env, &out)
}

// ---------- Shared immutable Hunspell handles ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateHunspell<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: JString<'local>,
    aff_bytes: JByteArray<'local>,
    dic_bytes: JByteArray<'local>,
) -> jlong {
    let id_str = read_jstring(&mut env, id).unwrap_or_else(|_| "en_US".to_string());
    let Ok(aff) = read_jbytes(&env, aff_bytes) else {
        return 0;
    };
    let Ok(dic) = read_jbytes(&env, dic_bytes) else {
        return 0;
    };
    let dict = Arc::new(HunspellDict::parse_bytes(&id_str, &aff, &dic));
    let mut reg = HUNSPELLS.lock().unwrap_or_else(|e| e.into_inner());
    for (i, slot) in reg.iter_mut().enumerate() {
        if slot.is_none() {
            *slot = Some(dict);
            return (i + 1) as jlong;
        }
    }
    reg.push(Some(dict));
    reg.len() as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyHunspell<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle <= 0 {
        return;
    }
    let idx = (handle - 1) as usize;
    let mut reg = HUNSPELLS.lock().unwrap_or_else(|e| e.into_inner());
    if idx < reg.len() {
        reg[idx] = None;
    }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellContains<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    word: JString<'local>,
) -> jboolean {
    let Some(dict) = get_hunspell(handle) else {
        return JNI_FALSE;
    };
    let Ok(w) = read_jstring(&mut env, word) else {
        return JNI_FALSE;
    };
    if dict.contains(&w) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellIsSuggestable<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jboolean {
    let Some(dict) = get_hunspell(handle) else {
        return JNI_FALSE;
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return JNI_FALSE;
    };
    if dict.is_suggestable(&w) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellHasLowercase<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jboolean {
    let Some(dict) = get_hunspell(handle) else {
        return JNI_FALSE;
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return JNI_FALSE;
    };
    if dict.has_lowercase_word(&w) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellHasCapitalized<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jboolean {
    let Some(dict) = get_hunspell(handle) else {
        return JNI_FALSE;
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return JNI_FALSE;
    };
    if dict.has_capitalized_form(&w) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellCapitalizedDisplay<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jstring {
    let Some(dict) = get_hunspell(handle) else {
        return std::ptr::null_mut();
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return std::ptr::null_mut();
    };
    match dict.capitalized_display(&w) {
        Some(disp) => new_jstring(&env, disp),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellIsNoSuggestLower<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jboolean {
    let Some(dict) = get_hunspell(handle) else {
        return JNI_FALSE;
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return JNI_FALSE;
    };
    if dict.is_no_suggest_lower(&w) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellExportSuggestable<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    min_len: jint,
    max_len: jint,
) -> jstring {
    let Some(dict) = get_hunspell(handle) else {
        return new_jstring(&env, "");
    };
    let words = dict.suggestable_words(min_len.max(0) as usize, max_len.max(0) as usize);
    let joined = words.join("\n");
    new_jstring(&env, &joined)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellExportCapitalized<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jstring {
    let Some(dict) = get_hunspell(handle) else {
        return new_jstring(&env, "");
    };
    let pairs = dict.capitalized_only_words();
    let mut out = String::with_capacity(pairs.len() * 18);
    for (k, disp) in pairs {
        out.push_str(&k);
        out.push('\t');
        out.push_str(&disp);
        out.push('\n');
    }
    new_jstring(&env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellCollectOsaMax2<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    lower: JString<'local>,
) -> jstring {
    let Some(dict) = get_hunspell(handle) else {
        return new_jstring(&env, "");
    };
    let Ok(w) = read_jstring(&mut env, lower) else {
        return new_jstring(&env, "");
    };
    let mut out = String::new();
    dict.collect_osa_max2(&w, |cand, dist| {
        out.push_str(cand);
        out.push('\t');
        out.push((b'0' + dist) as char);
        out.push('\n');
    });
    new_jstring(&env, &out)
}

// ---------- Harper grammar & candidate scoring ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHarperLint<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JString<'local>,
    profile: JString<'local>,
) -> jstring {
    let Ok(text_str) = read_jstring(&mut env, text) else {
        return std::ptr::null_mut();
    };
    let profile_str = read_jstring(&mut env, profile).unwrap_or_else(|_| "standard".to_string());
    let answer = harper::lint_text(&text_str, &profile_str);
    let json = serde_json::to_string(&answer).unwrap_or_else(|_| r#"{"Ok":[]}"#.to_string());
    new_jstring(&env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHarperScoreCandidates<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    prefix_clause: JString<'local>,
    suffix_clause: JString<'local>,
    candidates_json: JString<'local>,
) -> jstring {
    let prefix = read_jstring(&mut env, prefix_clause).unwrap_or_default();
    let suffix = read_jstring(&mut env, suffix_clause).unwrap_or_default();
    let cands_raw = read_jstring(&mut env, candidates_json).unwrap_or_else(|_| "[]".to_string());
    let candidates: Vec<String> = serde_json::from_str(&cands_raw).unwrap_or_default();
    let answer = harper::score_candidates(&prefix, &suffix, &candidates);
    let json = serde_json::to_string(&answer).unwrap_or_else(|_| r#"{"Ok":[]}"#.to_string());
    new_jstring(&env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHarperVersion<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    new_jstring(&env, harper::version())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn source_marker_contains_sha256_hex() {
        let raw = std::str::from_utf8(MCPHEE_JNI_SOURCE_MARKER).unwrap();
        let hex = raw
            .trim_end_matches('\0')
            .strip_prefix("MCPHEE_JNI_SHA256=")
            .expect("marker prefix");
        assert_eq!(hex.len(), 64);
        assert!(hex.bytes().all(|b| b.is_ascii_hexdigit()));
    }

    #[test]
    fn stateless_style_validation_and_harper_version_work() {
        assert_eq!(harper::version(), "harper-core-3.2");
        let resp = dispatch_stateless_json(
            r#"{"cmd":"validatePersonalStyle","args":{"bundle":{"schemaVersion":1}}}"#,
        );
        let parsed: serde_json::Value = serde_json::from_str(&resp).unwrap();
        assert_eq!(parsed["ok"], true);
        assert_eq!(parsed["result"]["valid"], true);
    }
}

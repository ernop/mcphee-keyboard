use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use mcphee_core::api::{
    dispatch_read_req, dispatch_stateless_json, dispatch_write_req, is_mutating_cmd,
    load_text_asset, parse_request,
};
use mcphee_core::harper;
use mcphee_core::hunspell::HunspellDict;
use mcphee_core::McPheeEngine;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock, RwLock};

mod typing_jni;

/// Deterministic SHA-256 marker over `mcphee-jni/` + `mcphee/core/` + `mcphee/typing/` + `mcphee/spec/`.
/// Embedded in the `.so` binary so `HarperLibraryTest` verifies both host x86_64 and
/// Android arm64-v8a libraries match the exact checked-in Rust and spec sources.
#[no_mangle]
#[used]
pub static MCPHEE_JNI_SOURCE_MARKER: &[u8] =
    concat!("MCPHEE_JNI_SHA256=", env!("MCPHEE_JNI_SOURCE_SHA256"), "\0").as_bytes();

static NEXT_ENGINE_ID: AtomicU64 = AtomicU64::new(1);
static NEXT_HUNSPELL_ID: AtomicU64 = AtomicU64::new(1);

static ENGINES: OnceLock<RwLock<HashMap<u64, Arc<RwLock<McPheeEngine>>>>> = OnceLock::new();
static HUNSPELLS: OnceLock<RwLock<HashMap<u64, Arc<HunspellDict>>>> = OnceLock::new();

fn engines_registry() -> &'static RwLock<HashMap<u64, Arc<RwLock<McPheeEngine>>>> {
    ENGINES.get_or_init(|| RwLock::new(HashMap::new()))
}

fn hunspells_registry() -> &'static RwLock<HashMap<u64, Arc<HunspellDict>>> {
    HUNSPELLS.get_or_init(|| RwLock::new(HashMap::new()))
}

fn insert_engine(engine: McPheeEngine) -> Result<u64, String> {
    let id = NEXT_ENGINE_ID.fetch_add(1, Ordering::Relaxed);
    if id == 0 || id > i64::MAX as u64 {
        return Err("MCPHEE_JNI_HANDLE_OVERFLOW: engine handle space exhausted".into());
    }
    let mut reg = engines_registry()
        .write()
        .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine registry write lock poisoned".to_string())?;
    reg.insert(id, Arc::new(RwLock::new(engine)));
    Ok(id)
}

fn remove_engine(handle: jlong) {
    if handle <= 0 {
        return;
    }
    let removed = engines_registry()
        .write()
        .ok()
        .and_then(|mut reg| reg.remove(&(handle as u64)));
    // Drop outside the registry lock so releasing large assets never stalls other handles.
    drop(removed);
}

pub(crate) fn get_engine(handle: jlong) -> Result<Arc<RwLock<McPheeEngine>>, String> {
    if handle <= 0 {
        return Err(format!("MCPHEE_JNI_INVALID_HANDLE: non-positive engine handle {handle}"));
    }
    let reg = engines_registry()
        .read()
        .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine registry read lock poisoned".to_string())?;
    reg.get(&(handle as u64))
        .cloned()
        .ok_or_else(|| format!("MCPHEE_JNI_INVALID_HANDLE: unknown engine handle {handle}"))
}

fn insert_hunspell(dict: HunspellDict) -> Result<u64, String> {
    let id = NEXT_HUNSPELL_ID.fetch_add(1, Ordering::Relaxed);
    if id == 0 || id > i64::MAX as u64 {
        return Err("MCPHEE_JNI_HANDLE_OVERFLOW: hunspell handle space exhausted".into());
    }
    let mut reg = hunspells_registry()
        .write()
        .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: hunspell registry write lock poisoned".to_string())?;
    reg.insert(id, Arc::new(dict));
    Ok(id)
}

fn remove_hunspell(handle: jlong) {
    if handle <= 0 {
        return;
    }
    let removed = hunspells_registry()
        .write()
        .ok()
        .and_then(|mut reg| reg.remove(&(handle as u64)));
    drop(removed);
}

pub(crate) fn get_hunspell(handle: jlong) -> Result<Arc<HunspellDict>, String> {
    if handle <= 0 {
        return Err(format!("MCPHEE_JNI_INVALID_HANDLE: non-positive hunspell handle {handle}"));
    }
    let reg = hunspells_registry()
        .read()
        .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: hunspell registry read lock poisoned".to_string())?;
    reg.get(&(handle as u64))
        .cloned()
        .ok_or_else(|| format!("MCPHEE_JNI_INVALID_HANDLE: unknown hunspell handle {handle}"))
}

fn throw_illegal_state(env: &mut JNIEnv, msg: &str) {
    if matches!(env.exception_check(), Ok(true)) {
        return;
    }
    let _ = env.throw_new("java/lang/IllegalStateException", msg);
}

fn panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        (*s).to_string()
    } else if let Some(s) = payload.downcast_ref::<String>() {
        s.clone()
    } else {
        "non-string panic payload".to_string()
    }
}

/// Guards every JNI export against Rust panics crossing the FFI boundary and enforces
/// JNI's pending-exception contract (never making JNI calls while an exception is pending).
pub(crate) fn ffi_guard<'local, T, F>(env: &mut JNIEnv<'local>, default_val: T, f: F) -> T
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<T, String>,
{
    if matches!(env.exception_check(), Ok(true)) {
        return default_val;
    }
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(val)) => val,
        Ok(Err(msg)) => {
            throw_illegal_state(env, &msg);
            default_val
        }
        Err(payload) => {
            let msg = format!("MCPHEE_JNI_PANIC: {}", panic_message(payload));
            throw_illegal_state(env, &msg);
            default_val
        }
    }
}

pub(crate) fn new_jstring(env: &mut JNIEnv, s: &str) -> Result<jstring, String> {
    if matches!(env.exception_check(), Ok(true)) {
        return Err("MCPHEE_JNI_PENDING_EXCEPTION".into());
    }
    env.new_string(s)
        .map(|js| js.into_raw())
        .map_err(|e| format!("MCPHEE_JNI_ALLOC_ERROR: new_string failed: {e}"))
}

pub(crate) fn read_jstring(env: &mut JNIEnv, input: JString) -> Result<String, String> {
    if input.is_null() {
        return Err("MCPHEE_JNI_BAD_ARG: null string".into());
    }
    env.get_string(&input)
        .map(|s| s.into())
        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: get_string failed: {e}"))
}

pub(crate) fn read_jbytes(env: &JNIEnv, arr: JByteArray) -> Result<Vec<u8>, String> {
    if arr.is_null() {
        return Err("MCPHEE_JNI_BAD_ARG: null byte array".into());
    }
    env.convert_byte_array(arr)
        .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: convert_byte_array failed: {e}"))
}

pub(crate) fn err_json(msg: &str) -> String {
    serde_json::json!({ "ok": false, "error": msg }).to_string()
}

fn format_classify_batch(dict: &HunspellDict, joined: &str) -> String {
    if joined.is_empty() {
        return String::new();
    }
    let words: Vec<&str> = joined.split('\n').collect();
    let (flags, caps) = dict.classify_batch(&words);
    let mut out = String::with_capacity(flags.len() + caps.len() * 18 + 1);
    for f in flags {
        out.push((b'0' + (f & 0x0f)) as char);
    }
    for (idx, disp) in caps {
        out.push('\n');
        out.push_str(&idx.to_string());
        out.push('\t');
        out.push_str(&disp);
    }
    out
}

// ---------- Build digest ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeBuildDigest<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let raw = std::str::from_utf8(MCPHEE_JNI_SOURCE_MARKER)
            .map_err(|e| format!("MCPHEE_JNI_DIGEST_INVALID: {e}"))?;
        let digest = raw
            .trim_end_matches('\0')
            .strip_prefix("MCPHEE_JNI_SHA256=")
            .ok_or_else(|| "MCPHEE_JNI_DIGEST_INVALID: missing prefix".to_string())?;
        new_jstring(env, digest)
    })
}

// ---------- Engine lifecycle & dispatch ----------

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeCreateEngine<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    ffi_guard(&mut env, 0, |_env| {
        let id = insert_engine(McPheeEngine::new())?;
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyEngine<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_engine(handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeEngineAttachHunspell<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    engine_handle: jlong,
    is_2026: jboolean,
    dict_handle: jlong,
) -> jboolean {
    ffi_guard(&mut env, JNI_FALSE, |_env| {
        let engine_arc = get_engine(engine_handle)?;
        let dict_arc = get_hunspell(dict_handle)?;
        let mut engine = engine_arc
            .write()
            .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine write lock poisoned".to_string())?;
        if is_2026 != JNI_FALSE {
            engine.dict_2026 = Some(dict_arc);
        } else {
            engine.primary_dict = Some(dict_arc);
        }
        Ok(JNI_TRUE)
    })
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
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let kind_str = read_jstring(env, kind)?;
        let bytes = read_jbytes(env, data)?;
        let engine_arc = get_engine(engine_handle)?;
        let resp = {
            let mut engine = engine_arc
                .write()
                .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine write lock poisoned".to_string())?;
            match load_text_asset(&mut engine, &kind_str, &bytes) {
                Ok(val) => serde_json::json!({ "ok": true, "result": val }).to_string(),
                Err(e) => err_json(&e),
            }
        };
        new_jstring(env, &resp)
    })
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
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let req = read_jstring(env, req_json)?;
        if engine_handle == 0 {
            let out = dispatch_stateless_json(&req);
            return new_jstring(env, &out);
        }
        let engine_arc = get_engine(engine_handle)?;
        let parsed = match parse_request(&req) {
            Ok(p) => p,
            Err(err) => return new_jstring(env, &err_json(&err)),
        };
        let out = if is_mutating_cmd(&parsed.cmd) {
            let mut engine = engine_arc
                .write()
                .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine write lock poisoned".to_string())?;
            dispatch_write_req(&mut engine, parsed)
        } else {
            let engine = engine_arc
                .read()
                .map_err(|_| "MCPHEE_JNI_LOCK_POISONED: engine read lock poisoned".to_string())?;
            dispatch_read_req(&engine, parsed)
        };
        new_jstring(env, &out)
    })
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
    ffi_guard(&mut env, 0, |env| {
        let id_str = read_jstring(env, id)?;
        if id_str.trim().is_empty() {
            return Err("MCPHEE_JNI_BAD_ARG: empty hunspell id".into());
        }
        let aff = read_jbytes(env, aff_bytes)?;
        let dic = read_jbytes(env, dic_bytes)?;
        let dict = HunspellDict::parse_bytes(&id_str, &aff, &dic)
            .map_err(|e| format!("MCPHEE_JNI_DICT_ERROR: {e}"))?;
        let handle = insert_hunspell(dict)?;
        Ok(handle as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeDestroyHunspell<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    ffi_guard(&mut env, (), |_env| {
        remove_hunspell(handle);
        Ok(())
    })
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
    ffi_guard(&mut env, JNI_FALSE, |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, word)?;
        Ok(if dict.contains(&w) { JNI_TRUE } else { JNI_FALSE })
    })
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
    ffi_guard(&mut env, JNI_FALSE, |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, lower)?;
        Ok(if dict.is_suggestable(&w) { JNI_TRUE } else { JNI_FALSE })
    })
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
    ffi_guard(&mut env, JNI_FALSE, |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, lower)?;
        Ok(if dict.has_lowercase_word(&w) { JNI_TRUE } else { JNI_FALSE })
    })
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
    ffi_guard(&mut env, JNI_FALSE, |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, lower)?;
        Ok(if dict.has_capitalized_form(&w) { JNI_TRUE } else { JNI_FALSE })
    })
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
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, lower)?;
        match dict.capitalized_display(&w) {
            Some(disp) => new_jstring(env, disp),
            None => Ok(std::ptr::null_mut()),
        }
    })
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
    ffi_guard(&mut env, JNI_FALSE, |env| {
        let dict = get_hunspell(handle)?;
        let w = read_jstring(env, lower)?;
        Ok(if dict.is_no_suggest_lower(&w) { JNI_TRUE } else { JNI_FALSE })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellClassifyBatch<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    words_joined: JString<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let dict = get_hunspell(handle)?;
        let joined = read_jstring(env, words_joined)?;
        let out = format_classify_batch(&dict, &joined);
        new_jstring(env, &out)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellExportSuggestable<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    min_len: jint,
    max_len: jint,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let dict = get_hunspell(handle)?;
        let words = dict.suggestable_words(min_len.max(0) as usize, max_len.max(0) as usize);
        let joined = words.join("\n");
        new_jstring(env, &joined)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHunspellExportCapitalized<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let dict = get_hunspell(handle)?;
        let pairs = dict.capitalized_only_words();
        let mut out = String::with_capacity(pairs.len() * 18);
        for (k, disp) in pairs {
            out.push_str(&k);
            out.push('\t');
            out.push_str(&disp);
            out.push('\n');
        }
        new_jstring(env, &out)
    })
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
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let text_str = read_jstring(env, text)?;
        let profile_str = read_jstring(env, profile)?;
        let answer = harper::lint_text(&text_str, &profile_str);
        let json = serde_json::to_string(&answer)
            .map_err(|e| format!("MCPHEE_JNI_SERIALIZE_ERROR: {e}"))?;
        new_jstring(env, &json)
    })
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
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        let prefix = read_jstring(env, prefix_clause)?;
        let suffix = read_jstring(env, suffix_clause)?;
        let cands_raw = read_jstring(env, candidates_json)?;
        let candidates: Vec<String> = serde_json::from_str(&cands_raw)
            .map_err(|e| format!("MCPHEE_JNI_BAD_ARG: invalid candidates JSON: {e}"))?;
        let answer = harper::score_candidates(&prefix, &suffix, &candidates);
        let json = serde_json::to_string(&answer)
            .map_err(|e| format!("MCPHEE_JNI_SERIALIZE_ERROR: {e}"))?;
        new_jstring(env, &json)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_fuseki_mcpheekeyboard_mcphee_McpheeNativeBridge_nativeHarperVersion<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    ffi_guard(&mut env, std::ptr::null_mut(), |env| {
        new_jstring(env, harper::version())
    })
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

    #[test]
    fn handles_are_monotonic_and_never_recycled() {
        let h1 = insert_engine(McPheeEngine::new()).unwrap();
        remove_engine(h1 as jlong);
        let h2 = insert_engine(McPheeEngine::new()).unwrap();
        assert!(h2 > h1, "expected monotonic handle id ({h2} > {h1})");
        assert!(get_engine(h1 as jlong).is_err());
        assert!(get_engine(h2 as jlong).is_ok());
        remove_engine(h2 as jlong);
    }

    #[test]
    fn classify_batch_encodes_flags_and_capitalized_displays() {
        let dict = HunspellDict::parse(
            "test",
            "SET UTF-8\nNOSUGGEST !\n",
            "4\napple\nLondon\nSecret/!\nbadword/!\n",
        )
        .unwrap();
        let encoded = format_classify_batch(&dict, "apple\nlondon\nsecret\nmissing");
        let lines: Vec<&str> = encoded.lines().collect();
        assert_eq!(lines[0].len(), 4);
        let f0 = lines[0].as_bytes()[0] - b'0';
        let f1 = lines[0].as_bytes()[1] - b'0';
        let f2 = lines[0].as_bytes()[2] - b'0';
        let f3 = lines[0].as_bytes()[3] - b'0';
        assert_ne!(f0 & 1, 0, "apple suggestable");
        assert_ne!(f0 & 8, 0, "apple has_lower");
        assert_ne!(f1 & 2, 0, "london has_cap");
        assert_eq!(f1 & 1, 0, "london not lowercase suggestable");
        assert_ne!(f2 & 4, 0, "secret no_suggest");
        assert_eq!(f3, 0, "missing has no flags");
        assert!(lines.contains(&"1\tLondon"));
    }
}

//! JNI surface for `com.shaderlay.app.engine.NativeEngine`.

mod egl;
mod engine;
mod gfx;
mod probe;

use engine::{Client, Cmd, Config, Handle};
use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jfloat, jint, jobject, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use ndk::native_window::NativeWindow;
use std::path::PathBuf;
use std::sync::Mutex;

static ENGINE: Mutex<Option<Handle>> = Mutex::new(None);

/// Run `f` with a client for the render thread. The global lock is held only long enough to
/// clone the client, never while waiting on the render thread.
fn with_engine<T>(f: impl FnOnce(&Client) -> T) -> Option<T> {
    let client = ENGINE.lock().unwrap().as_ref().map(|h| h.client.clone())?;
    Some(f(&client))
}

fn jstr(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    env.get_string(s).ok().map(Into::into)
}

fn to_jstring(env: &mut JNIEnv, s: Option<String>) -> jstring {
    match s {
        Some(s) => env
            .new_string(s)
            .map(|j| j.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeInit(
    mut env: JNIEnv,
    _this: JObject,
    cache_dir: JString,
) {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("ShaderlayEngine"),
    );
    if let Some(dir) = jstr(&mut env, &cache_dir) {
        // librashader resolves its cache through XDG paths. Set once at startup, before any
        // engine thread exists.
        std::env::set_var("XDG_CACHE_HOME", &dir);
    }
    std::panic::set_hook(Box::new(|info| log::error!("panic: {info}")));
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeStart(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    {
        let mut slot = ENGINE.lock().unwrap();
        if slot.as_ref().is_some_and(Handle::alive) {
            return std::ptr::null_mut();
        }
        // A handle whose render thread died (it caught a panic) is replaced; dropping it joins
        // a thread that has already ended.
        drop(slot.take());
    }
    // EGL setup takes a while; don't hold the lock through it, or calls from the main thread
    // (config, sensors) wait on it. Starts come from one thread, so nothing races in between.
    match Handle::start() {
        Ok(h) => {
            ENGINE.lock().unwrap().get_or_insert(h);
            std::ptr::null_mut()
        }
        Err(e) => to_jstring(&mut env, Some(format!("{e:#}"))),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeStop(
    _env: JNIEnv,
    _this: JObject,
) {
    let handle = ENGINE.lock().unwrap().take();
    drop(handle);
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeCaptureSurface(
    env: JNIEnv,
    _this: JObject,
    width: jint,
    height: jint,
) -> jobject {
    let window = with_engine(|h| h.request(|tx| Cmd::CaptureSize(width, height, tx)));
    match window {
        Some(Ok(Ok(w))) => unsafe { w.to_surface(env.get_raw()) },
        Some(Ok(Err(e))) | Some(Err(e)) => {
            log::error!("capture surface: {e:#}");
            std::ptr::null_mut()
        }
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetOutput(
    env: JNIEnv,
    _this: JObject,
    surface: JObject,
    width: jint,
    height: jint,
) {
    let out = if surface.is_null() {
        None
    } else {
        unsafe { NativeWindow::from_surface(env.get_raw(), surface.as_raw()) }
            .map(|w| (w, width, height))
    };
    let _ = with_engine(|h| h.request(|tx| Cmd::Output(out, tx)));
}

/// The in-app preview surface, or null to detach it.
#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetPreview(
    env: JNIEnv,
    _this: JObject,
    surface: JObject,
    width: jint,
    height: jint,
) {
    let out = if surface.is_null() {
        None
    } else {
        unsafe { NativeWindow::from_surface(env.get_raw(), surface.as_raw()) }.map(|w| (w, width, height))
    };
    let _ = with_engine(|h| h.request(|tx| Cmd::Preview(out, tx)));
}

/// Stop using the screen capture; the engine keeps running for the preview.
#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeStopCapture(_env: JNIEnv, _this: JObject) {
    with_engine(|h| h.tx.send(Cmd::StopCapture));
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeLoadPreset(
    mut env: JNIEnv,
    _this: JObject,
    path: JString,
) -> jstring {
    let path = jstr(&mut env, &path).map(PathBuf::from);
    let result = with_engine(|h| h.request(|tx| Cmd::LoadPreset(path, tx)));
    let json = match result {
        Some(Ok(Ok((params, sensors)))) => {
            serde_json::json!({ "params": params, "usesSensors": sensors })
        }
        Some(Ok(Err(e))) | Some(Err(e)) => serde_json::json!({ "error": format!("{e:#}") }),
        None => serde_json::json!({ "error": "engine not running" }),
    };
    to_jstring(&mut env, Some(json.to_string()))
}

/// Motion readings in screen space: accelerometer (m/s², gravity included), gyroscope (rad/s),
/// and the resting accelerometer reading the shader measures tilt against.
#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetSensors(
    env: JNIEnv,
    _this: JObject,
    values: jni::objects::JFloatArray,
) {
    let mut v = [0f32; 9];
    if env.get_float_array_region(&values, 0, &mut v).is_err() {
        return;
    }
    with_engine(|h| {
        // Never wait on the render thread from the sensor callback; a skipped reading is fine.
        if let Ok(mut s) = h.sensors.try_lock() {
            *s = engine::Sensors {
                accelerometer: [v[0], v[1], v[2]],
                gyroscope: [v[3], v[4], v[5]],
                accelerometer_rest: [v[6], v[7], v[8]],
            };
        }
    });
}

/// Parameter metadata for a preset, without needing the renderer.
#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativePresetParams(
    mut env: JNIEnv,
    _this: JObject,
    path: JString,
) -> jstring {
    use librashader::presets::ShaderPreset;
    let Some(path) = jstr(&mut env, &path) else {
        return std::ptr::null_mut();
    };
    let mut sensors = false;
    let result = (|| -> anyhow::Result<Vec<engine::Param>> {
        let preset = ShaderPreset::try_parse(&path, engine::features())?;
        sensors = engine::uses_sensors(&preset);
        let mut params: Vec<_> = librashader::presets::get_parameter_meta(&preset)?
            .map(|m| engine::Param {
                id: m.id.to_string(),
                description: m.description,
                initial: m.initial,
                minimum: m.minimum,
                maximum: m.maximum,
                step: m.step,
                value: m.initial,
            })
            .collect();
        params.sort_by(|a, b| a.id.cmp(&b.id));
        Ok(params)
    })();
    let json = match result {
        Ok(params) => serde_json::json!({ "params": params, "usesSensors": sensors }),
        Err(e) => serde_json::json!({ "error": format!("{e:#}") }),
    };
    to_jstring(&mut env, Some(json.to_string()))
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetParameter(
    mut env: JNIEnv,
    _this: JObject,
    id: JString,
    value: jfloat,
) {
    if let Some(id) = jstr(&mut env, &id) {
        with_engine(|h| h.tx.send(Cmd::SetParam(id, value)));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetConfig(
    mut env: JNIEnv,
    _this: JObject,
    json: JString,
) {
    let Some(json) = jstr(&mut env, &json) else {
        return;
    };
    match serde_json::from_str::<Config>(&json) {
        Ok(c) => {
            with_engine(|h| h.tx.send(Cmd::Config(c)));
        }
        Err(e) => log::error!("bad config {json}: {e}"),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeResetDetection(
    _env: JNIEnv,
    _this: JObject,
) {
    with_engine(|h| h.tx.send(Cmd::ResetDetection));
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSetPaused(
    _env: JNIEnv,
    _this: JObject,
    paused: jboolean,
) {
    with_engine(|h| h.tx.send(Cmd::Paused(paused != JNI_FALSE)));
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeSnapshot(
    mut env: JNIEnv,
    _this: JObject,
    path: JString,
) -> jstring {
    let Some(path) = jstr(&mut env, &path) else {
        return std::ptr::null_mut();
    };
    let r = with_engine(|h| h.request(|tx| Cmd::Snapshot(PathBuf::from(path), tx)));
    let err = match r {
        Some(Ok(Ok(()))) => None,
        Some(Ok(Err(e))) | Some(Err(e)) => Some(format!("{e:#}")),
        None => Some("engine not running".into()),
    };
    to_jstring(&mut env, err)
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeStatus(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let json = with_engine(|h| serde_json::to_string(&*h.status.lock().unwrap()).ok()).flatten();
    to_jstring(&mut env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_shaderlay_app_engine_NativeEngine_nativeIsRunning(
    _env: JNIEnv,
    _this: JObject,
) -> jboolean {
    // Running means the render thread is alive, not just that a handle exists: after a panic
    // the handle stays until the next start replaces it.
    if ENGINE.lock().unwrap().as_ref().is_some_and(Handle::alive) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

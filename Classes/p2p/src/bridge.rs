use jni::{JNIEnv, objects::{JClass, JString}, sys::{jint, jstring}};
use std::{ptr::null_mut, sync::OnceLock};
use tokio::runtime::Runtime;

static RUNTIME: OnceLock<Runtime> = OnceLock::new();

fn runtime() -> &'static Runtime {
	RUNTIME.get_or_init(|| Runtime::new().expect("P2P runtime initialization failed"))
}

fn result(env: &mut JNIEnv, value: Result<String, anyhow::Error>) -> jstring {
	match value {
		Ok(value) => match env.new_string(value) {
			Ok(value) => value.into_raw(),
			Err(_) => null_mut(),
		},
		Err(error) => {
			let _ = env.throw_new("java/lang/IllegalStateException", format!("{error:#}"));
			null_mut()
		}
	}
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_garymb_ygomobile_network_P2pBridge_hostNative(mut env: JNIEnv, _class: JClass, port: jint, relay: JString) -> jstring {
	if !(1..=65535).contains(&port) {
		return result(&mut env, Err(anyhow::anyhow!("Invalid local port")));
	}
	let relay: String = match env.get_string(&relay) {
		Ok(value) => value.into(),
		Err(_) => return null_mut(),
	};
	let value: Result<String, anyhow::Error> = runtime().block_on(crate::host(port as u16, relay));
	result(&mut env, value)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_garymb_ygomobile_network_P2pBridge_joinNative(mut env: JNIEnv, _class: JClass, code: JString, relay: JString) -> jstring {
	let code: String = match env.get_string(&code) {
		Ok(value) => value.into(),
		Err(_) => return null_mut(),
	};
	let relay: String = match env.get_string(&relay) {
		Ok(value) => value.into(),
		Err(_) => return null_mut(),
	};
	let value: Result<String, anyhow::Error> = runtime().block_on(crate::join(code, relay));
	result(&mut env, value)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_garymb_ygomobile_network_P2pBridge_stopNative(_env: JNIEnv, _class: JClass) {
	runtime().block_on(crate::stop());
}

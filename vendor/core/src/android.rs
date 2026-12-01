use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::JObject;
use jni::{jni_mangle, EnvUnowned};

#[jni_mangle("org.opents.android.OpenTsApplication")]
pub fn initialize_tls<'caller>(
    mut env: EnvUnowned<'caller>,
    _application: JObject<'caller>,
    context: JObject<'caller>,
) {
    env.with_env(|env| rustls_platform_verifier::android::init_with_env(env, context))
        .resolve::<ThrowRuntimeExAndDefault>();
}

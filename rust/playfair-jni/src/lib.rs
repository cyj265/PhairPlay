//! Rust JNI boundary over the unmodified RPiPlay `playfair` C decryption core.
//!
//! Replaces `app/src/main/cpp/fairplay_jni.c` when `USE_RUST_JNI=ON`. The exported symbol,
//! input validation contract, and `libplayfair.so` name are identical to the legacy C bridge,
//! so Kotlin sources (`FairPlay.kt`) require no changes.
//!
//! Zero external crates and no build script: the JNI table declarations are vendored in
//! `jni_sys.rs` and the C sources are compiled by CMake into the same `playfair` target.

#![no_std]
#![allow(non_snake_case)]

mod jni_sys;

use core::ptr::null_mut;
use jni_sys::{jbyteArray, jobject, jsize, JNIEnv, JNI_ABORT};

extern "C" {
    /// Returns 0 on success, non-zero when the key message fails validation.
    fn playfair_decrypt(message3: *mut u8, cipher_text: *mut u8, key_out: *mut u8) -> i32;
    fn abort() -> !;
}

#[panic_handler]
fn panic(_info: &core::panic::PanicInfo) -> ! {
    // Never unwind across the JNI boundary; terminate the process on unexpected panic.
    unsafe { abort() }
}

const KEY_MESSAGE_LEN: jsize = 164;
const CIPHER_LEN: jsize = 72;
const OUTPUT_LEN: jsize = 16;

/// `FairPlay.nativePlayfairDecrypt(keyMessage, cipher) -> ByteArray?`
///
/// `playfair_decrypt` reads fixed offsets from the 164-byte phase-2 key message and the
/// 72-byte FairPlay-wrapped key, writing a 16-byte AES key. Validating sizes and allocation
/// results here turns malformed peer input into a clean Kotlin-side null instead of a native
/// out-of-bounds read.
#[no_mangle]
pub unsafe extern "C" fn Java_com_phairplay_airplay_handshake_FairPlay_nativePlayfairDecrypt(
    env: *mut JNIEnv,
    _this: jobject,
    key_message: jbyteArray,
    cipher: jbyteArray,
) -> jbyteArray {
    let functions = &**env;
    let (Some(get_len), Some(get_elems), Some(rel_elems), Some(new_arr), Some(set_region)) = (
        functions.GetArrayLength,
        functions.GetByteArrayElements,
        functions.ReleaseByteArrayElements,
        functions.NewByteArray,
        functions.SetByteArrayRegion,
    ) else {
        return null_mut();
    };

    if key_message.is_null() || cipher.is_null() {
        return null_mut();
    }
    if get_len(env, key_message) < KEY_MESSAGE_LEN || get_len(env, cipher) < CIPHER_LEN {
        return null_mut();
    }

    let km = get_elems(env, key_message, null_mut());
    if km.is_null() {
        return null_mut();
    }
    let ct = get_elems(env, cipher, null_mut());
    if ct.is_null() {
        rel_elems(env, key_message, km, JNI_ABORT);
        return null_mut();
    }

    let mut out = [0u8; OUTPUT_LEN as usize];
    // SAFETY: both arrays are validated above to cover every offset read by playfair_decrypt
    // (message3[0..164], cipherText[16..32] and [56..72]), and `out` has 16 writable bytes.
    let rc = playfair_decrypt(km as *mut u8, ct as *mut u8, out.as_mut_ptr());

    rel_elems(env, key_message, km, JNI_ABORT);
    rel_elems(env, cipher, ct, JNI_ABORT);
    if rc != 0 {
        // Malformed key message (e.g. invalid mode byte): same clean null as the C bridge.
        return null_mut();
    }

    let result = new_arr(env, OUTPUT_LEN);
    if result.is_null() {
        return null_mut();
    }
    set_region(env, result, 0, OUTPUT_LEN, out.as_ptr() as *const i8);
    result
}

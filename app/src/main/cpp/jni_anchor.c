// Anchor for the Rust JNI bridge in libplayfair_jni.a.
//
// A shared library does not call the JNI entry point itself — Android resolves it via
// dlsym — so a normal static-library link would drop the symbol. Referencing it from
// this small translation unit makes the linker extract only the Rust object that defines
// it, avoiding --whole-archive (which would drag in all of compiler_builtins and inflate
// libplayfair.so by several megabytes).
extern void Java_com_phairplay_airplay_handshake_FairPlay_nativePlayfairDecrypt(void);

__attribute__((used))
void *const playfair_jni_anchor =
    (void *)&Java_com_phairplay_airplay_handshake_FairPlay_nativePlayfairDecrypt;

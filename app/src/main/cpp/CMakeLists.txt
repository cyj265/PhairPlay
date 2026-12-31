cmake_minimum_required(VERSION 3.22.1)
project(phairplay C CXX)

# Optional Rust JNI boundary for the PlayFair bridge (batch A of the native migration).
# Default OFF so builds without a Rust toolchain remain unchanged; set USE_RUST_JNI=ON
# (via -D or environment variable) to compile rust/playfair-jni and link it into
# libplayfair.so. The exported JNI symbol and Kotlin sources stay identical.
if(DEFINED ENV{USE_RUST_JNI})
    # Force the cache value so ON/OFF can be switched without wiping CMakeCache.txt.
    set(USE_RUST_JNI "$ENV{USE_RUST_JNI}" CACHE BOOL "Use Rust JNI bridge for PlayFair" FORCE)
else()
    option(USE_RUST_JNI "Use Rust JNI bridge for PlayFair" ON)
endif()

# RPiPlay's FairPlay (playfair) implementation → libplayfair.so.
if(USE_RUST_JNI)
    find_program(RUST_CARGO NAMES cargo)
    if(NOT RUST_CARGO)
        if(EXISTS "$ENV{USERPROFILE}/.cargo/bin/cargo.exe")
            set(RUST_CARGO "$ENV{USERPROFILE}/.cargo/bin/cargo.exe")
        else()
            message(FATAL_ERROR "USE_RUST_JNI=ON but cargo was not found")
        endif()
    endif()

    if(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(RUST_TARGET "armv7-linux-androideabi")
    elseif(ANDROID_ABI STREQUAL "arm64-v8a")
        set(RUST_TARGET "aarch64-linux-android")
    elseif(ANDROID_ABI STREQUAL "x86")
        set(RUST_TARGET "i686-linux-android")
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(RUST_TARGET "x86_64-linux-android")
    else()
        message(FATAL_ERROR "Unsupported ANDROID_ABI for Rust: ${ANDROID_ABI}")
    endif()

    string(REPLACE "-" "_" RUST_TARGET_ENV "${RUST_TARGET}")
    get_filename_component(NDK_TOOLCHAIN_BIN "${CMAKE_C_COMPILER}" DIRECTORY)
    set(RUST_MANIFEST "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/playfair-jni/Cargo.toml")
    set(RUST_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/rust-target")
    set(RUST_PLAYFAIR_LIB "${RUST_TARGET_DIR}/${RUST_TARGET}/release/libplayfair_jni.a")

    add_custom_command(
        OUTPUT "${RUST_PLAYFAIR_LIB}"
        COMMAND ${CMAKE_COMMAND} -E env
            "AR_${RUST_TARGET_ENV}=${NDK_TOOLCHAIN_BIN}/llvm-ar"
            "CARGO_TARGET_DIR=${RUST_TARGET_DIR}"
            "${RUST_CARGO}" build --release --target "${RUST_TARGET}"
            --manifest-path "${RUST_MANIFEST}"
        DEPENDS
            "${RUST_MANIFEST}"
            "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/playfair-jni/src/lib.rs"
            "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/playfair-jni/src/jni_sys.rs"
        WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/playfair-jni"
        COMMENT "Building Rust playfair-jni for ${RUST_TARGET}"
        VERBATIM)
    add_custom_target(playfair_rust DEPENDS "${RUST_PLAYFAIR_LIB}")

    add_library(playfair SHARED
        jni_anchor.c
        playfair/playfair.c
        playfair/omg_hax.c
        playfair/hand_garble.c
        playfair/modified_md5.c
        playfair/sap_hash.c)
    add_dependencies(playfair playfair_rust)
    # jni_anchor.c references the Rust JNI symbol explicitly, so the linker extracts
    # only that object from libplayfair_jni.a (no --whole-archive / compiler_builtins bloat).
    target_link_libraries(playfair PRIVATE "${RUST_PLAYFAIR_LIB}")
    target_link_options(playfair PRIVATE "-Wl,--gc-sections")
else()
    add_library(playfair SHARED
        fairplay_jni.c
        playfair/playfair.c
        playfair/omg_hax.c
        playfair/hand_garble.c
        playfair/modified_md5.c
        playfair/sap_hash.c)
endif()

target_include_directories(playfair PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/playfair)

# The reverse-engineered C triggers benign warnings; keep them non-fatal.
target_compile_options(playfair PRIVATE -w)

# Apple's open-source ALAC decoder + a JNI bridge → libalac.so. Decodes macOS system-audio
# AirPlay (codec type 2 / ALAC), which this TV has no hardware codec for.
add_library(alac SHARED
    alac_jni.cpp
    alac/ALACDecoder.cpp
    alac/ALACBitUtilities.c
    alac/ag_dec.c
    alac/dp_dec.c
    alac/matrix_dec.c
    alac/EndianPortable.c)

target_include_directories(alac PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/alac)

# Upstream Apple code triggers benign sign/comparison warnings; keep them non-fatal.
target_compile_options(alac PRIVATE -w)

# __android_log_print for native error logging.
find_library(log-lib log)
target_link_libraries(alac ${log-lib})

# wpa_supplicant control-interface client used to inject the Wi-Fi Display Sink IE.
# The app-level WifiP2pManager.setWFDInfo() needs the signature-level
# CONFIGURE_WIFI_DISPLAY permission, so on a normal install the only path is root.
#
# This is an executable, but it must be named libwfdctl.so: only that naming makes AGP
# package it into the APK's jniLibs, extract it to nativeLibraryDir with the executable
# bit set, and allow `su -c libwfdctl.so ...`.
add_executable(wfdctl wfdctl.c)
set_target_properties(wfdctl PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "wfdctl.so")

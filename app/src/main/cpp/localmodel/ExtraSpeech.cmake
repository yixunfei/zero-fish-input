# Android uses the already packaged, hash-checked reduced ORT. Only the CPU
# SenseVoice recognizer is compiled. No TTS, FST rules or provider loaders.
set(asr "${EXTRA_SPEECH_SOURCE}")
set(rs_arm64-v8a "aarch64-linux-android")
# Upstream ARMv7 kernels contain NEON assembly, matching the NDK's ARMv7 baseline.
set(rs_armeabi-v7a "thumbv7neon-linux-androideabi")
set(rs_x86_64 "x86_64-linux-android")
set(triple "${rs_${ANDROID_ABI}}")
if(NOT triple)
    message(FATAL_ERROR "Unsupported speech ABI")
endif()
find_program(RUSTC rustc REQUIRED)
set(rlib "${CMAKE_CURRENT_BINARY_DIR}/libtinyasr.rlib")
set(tiny "${CMAKE_CURRENT_BINARY_DIR}/libtiny_speech.a")
file(GLOB_RECURSE tiny_sources CONFIGURE_DEPENDS "${asr}/tinyasr/src/*.rs")
add_custom_command(OUTPUT "${tiny}"
    COMMAND "${RUSTC}" --edition=2024 --target "${triple}" --crate-type=rlib --crate-name=tinyasr
        --cfg "feature=\"std\"" -C opt-level=3 -C relocation-model=pic
        "${asr}/tinyasr/src/lib.rs" -o "${rlib}"
    COMMAND "${RUSTC}" --edition=2024 --target "${triple}" --crate-type=staticlib
        --extern "tinyasr=${rlib}" -C opt-level=3 -C relocation-model=pic
        "${CMAKE_CURRENT_SOURCE_DIR}/TinySpeech.rs" -o "${tiny}"
    DEPENDS ${tiny_sources} TinySpeech.rs
    VERBATIM)

set(onnx_sources)
foreach(name base64-decode bbpe file-utils math offline-ctc-greedy-search-decoder
        offline-sense-voice-model offline-stream onnx-utils pad-sequence resample symbol-table text-utils)
    list(APPEND onnx_sources "${asr}/sherpa-onnx/csrc/${name}.cc")
endforeach()
add_library(zeroinput_asr SHARED SpeechReader.cpp OnnxSpeech.cpp ${onnx_sources} "${tiny}"
    "${FBANK_CORE}/online-feature.cc"
    "${FBANK_CORE}/feature-mfcc.cc"
    "${FBANK_CORE}/feature-raw-audio-samples.cc"
    "${FBANK_CORE}/whisper-feature.cc")
# Compiling the Eigen and ORT headers concurrently has a high peak memory cost.
set_property(GLOBAL APPEND PROPERTY JOB_POOLS speech_compile=2)
set_property(TARGET zeroinput_asr PROPERTY JOB_POOL_COMPILE speech_compile)
target_compile_features(zeroinput_asr PRIVATE cxx_std_17)
target_compile_definitions(zeroinput_asr PRIVATE EIGEN_MPL2_ONLY)
target_include_directories(zeroinput_asr PRIVATE "${asr}" "${asr}/headers" "${FBANK_SOURCE}" "${KISSFFT_SOURCE}")
target_compile_options(zeroinput_asr PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections $<$<CONFIG:Debug>:-O2>)
target_link_options(zeroinput_asr PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined)
target_link_directories(zeroinput_asr PRIVATE "${asr}/jni/${ANDROID_ABI}")
target_link_libraries(zeroinput_asr PRIVATE "${tiny}" zeroinput_fbank onnxruntime android log z dl)

if(ZI_VERIFY_VOX AND CMAKE_BUILD_TYPE STREQUAL "Debug")
    set(vox "${asr}/vox/${ANDROID_ABI}")
    target_sources(zeroinput_asr PRIVATE VoxSpeech.cpp)
    target_include_directories(zeroinput_asr PRIVATE "${vox}/include")
    target_compile_definitions(zeroinput_asr PRIVATE ZI_VERIFY_VOX)
    foreach(lib MNN sherpa-mnn-c-api)
        add_library(${lib} SHARED IMPORTED)
        set_target_properties(${lib} PROPERTIES IMPORTED_LOCATION "${vox}/lib/lib${lib}.so")
        target_link_libraries(zeroinput_asr PRIVATE ${lib})
    endforeach()
endif()

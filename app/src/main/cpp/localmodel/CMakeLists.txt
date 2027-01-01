cmake_minimum_required(VERSION 3.22)
project(zeroinput_local_inference LANGUAGES C CXX)

if(NOT ANDROID OR NOT IS_DIRECTORY "${LLAMA_CPP_SOURCE}/ggml" OR
        NOT IS_DIRECTORY "${FBANK_SOURCE}/kaldi-native-fbank" OR NOT IS_DIRECTORY "${KISSFFT_SOURCE}")
    message(FATAL_ERROR "Prepare the reviewed local model sources with tools/local-models/prepare-native.py")
endif()

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_HTTPLIB OFF CACHE BOOL "" FORCE)

add_subdirectory("${LLAMA_CPP_SOURCE}" llama EXCLUDE_FROM_ALL)
foreach(cpu_target llama ggml ggml-base ggml-cpu)
    target_compile_options(${cpu_target} PRIVATE $<$<CONFIG:Debug>:-O2>)
endforeach()
set(FBANK_CORE "${FBANK_SOURCE}/kaldi-native-fbank/csrc")
add_library(zeroinput_fbank STATIC
    "${FBANK_CORE}/feature-fbank.cc"
    "${FBANK_CORE}/feature-functions.cc"
    "${FBANK_CORE}/feature-window.cc"
    "${FBANK_CORE}/kaldi-math.cc"
    "${FBANK_CORE}/mel-computations.cc"
    "${FBANK_CORE}/rfft.cc"
    "${KISSFFT_SOURCE}/kiss_fft.c"
    "${KISSFFT_SOURCE}/kiss_fftr.c")
target_include_directories(zeroinput_fbank PRIVATE "${FBANK_SOURCE}" "${KISSFFT_SOURCE}")
target_compile_definitions(zeroinput_fbank PRIVATE kiss_fft_scalar=float)

add_library(zeroinput_local_inference SHARED LlamaTextRuntime.cpp VoiceFeatures.cpp)
target_compile_features(zeroinput_local_inference PRIVATE cxx_std_17)
if(ZI_PUBLIC_TEXT_BENCHMARK)
    target_compile_definitions(zeroinput_local_inference PRIVATE $<$<CONFIG:Debug>:ZI_PUBLIC_TEXT_BENCHMARK>)
endif()
target_include_directories(zeroinput_local_inference PRIVATE "${FBANK_SOURCE}")
target_compile_options(zeroinput_local_inference PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(zeroinput_local_inference PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined)
target_link_libraries(zeroinput_local_inference PRIVATE llama zeroinput_fbank log)

include(Speech.cmake)
include(ExtraSpeech.cmake)

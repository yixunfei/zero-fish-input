# The upstream Android binary includes an OpenMP runtime that aborts on some
# virtual CPUs. Build the reviewed CPU graph without OpenMP or GPU discovery.
foreach(option OPENMP SIMPLEOMP VULKAN RUNTIME_CPU AVX AVX2 AVX512 ARM82
        PIXEL PIXEL_ROTATE PIXEL_AFFINE PIXEL_DRAWING C_API INSTALL_SDK
        BUILD_TOOLS BUILD_EXAMPLES BUILD_TESTS BUILD_BENCHMARK SHARED_LIB)
    set(NCNN_${option} OFF CACHE BOOL "" FORCE)
endforeach()
set(NCNN_DISABLE_EXCEPTION OFF CACHE BOOL "" FORCE)
# Restrict the build to the layer set of the pinned sherpa-ncnn CPU recipe.
foreach(layer absval argmax batchnorm bias bnll deconvolution elu exp log lrn mvn pooling
        power prelu proposal roipooling scale spp threshold tile convolutiondepthwise
        normalize priorbox detectionoutput interp deconvolutiondepthwise shufflechannel
        instancenorm clip reorg yolodetectionoutput yolov3detectionoutput psroipooling
        roialign hardsigmoid selu hardswish noop pixelshuffle deepcopy mish statisticspooling
        swish groupnorm softplus gru multiheadattention pooling1d convolution3d
        convolutiondepthwise3d pooling3d deconvolution3d deconvolutiondepthwise3d einsum
        deformableconv2d fold unfold gridsample cumulativesum copyto erf diag celu shrink
        rmsnorm spectrogram inversespectrogram relpositionalencoding makepadmask relshift)
    set(WITH_LAYER_${layer} OFF CACHE BOOL "" FORCE)
endforeach()
add_subdirectory("${NCNN_SOURCE}" ncnn EXCLUDE_FROM_ALL)
target_compile_options(ncnn PRIVATE $<$<CONFIG:Debug>:-O2>)

set(speech_sources)
foreach(name context-graph conv-emformer-model decoder endpoint features file-utils
        greedy-search-decoder hypothesis lstm-model math meta-data model modified-beam-search-decoder
        parse-options poolingmodulenoproj recognizer resample simpleupsample stack
        stream symbol-table tensorasstrided text-utils zipformer-model)
    list(APPEND speech_sources "${SHERPA_SOURCE}/sherpa-ncnn/csrc/${name}.cc")
endforeach()
add_library(zeroinput_speech SHARED NcnnDictation.cpp ${speech_sources}
    "${FBANK_CORE}/online-feature.cc"
    "${FBANK_CORE}/feature-mfcc.cc"
    "${FBANK_CORE}/feature-raw-audio-samples.cc"
    "${FBANK_CORE}/whisper-feature.cc")
target_compile_features(zeroinput_speech PRIVATE cxx_std_17)
target_include_directories(zeroinput_speech PRIVATE "${SHERPA_SOURCE}" "${FBANK_SOURCE}" "${KISSFFT_SOURCE}")
target_compile_options(zeroinput_speech PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections $<$<CONFIG:Debug>:-O2>)
target_link_options(zeroinput_speech PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined)
target_link_libraries(zeroinput_speech PRIVATE ncnn zeroinput_fbank android log)

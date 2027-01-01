#include <jni.h>
#include <array>
#include <memory>
#include <string>

#include "sherpa-ncnn/csrc/recognizer.h"
#include "sherpa-ncnn/csrc/stream.h"

namespace {
struct Reader {
    sherpa_ncnn::Recognizer recognizer;
    std::unique_ptr<sherpa_ncnn::Stream> stream;
    int samples = 0;
    bool finished = false;
    explicit Reader(const sherpa_ncnn::RecognizerConfig& config)
        : recognizer(config), stream(recognizer.CreateStream()) {}
};

// The model worker owns the reader exclusively. Cancellation never calls JNI on another thread.
Reader* reader(jlong handle) { return reinterpret_cast<Reader*>(handle); }
constexpr int kRate = 16000;
constexpr int kChunk = 1600;
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_zeroinput_ime_localmodel_NcnnDictation_nativeOpen(JNIEnv* env, jobject, jintArray files) {
    if (!files || env->GetArrayLength(files) != 7) return 0;
    std::array<jint, 7> descriptors{};
    env->GetIntArrayRegion(files, 0, 7, descriptors.data());
    if (env->ExceptionCheck()) return 0;
    try {
        sherpa_ncnn::RecognizerConfig config;
        auto& model = config.model_config;
        std::string* paths[] = {&model.encoder_param, &model.encoder_bin, &model.decoder_param,
            &model.decoder_bin, &model.joiner_param, &model.joiner_bin, &model.tokens};
        for (size_t i = 0; i < descriptors.size(); ++i) {
            if (descriptors[i] < 0) return 0;
            *paths[i] = "/proc/self/fd/" + std::to_string(descriptors[i]);
        }
        model.use_vulkan_compute = false;
        model.encoder_opt.num_threads = model.decoder_opt.num_threads = model.joiner_opt.num_threads = 1;
        config.decoder_config.method = "greedy_search";
        config.enable_endpoint = false;
        auto value = std::make_unique<Reader>(config);
        if (!value->stream) return 0;
        return reinterpret_cast<jlong>(value.release());
    } catch (...) { return 0; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_zeroinput_ime_localmodel_NcnnDictation_nativeFeed(
        JNIEnv* env, jobject, jlong handle, jshortArray pcm, jint offset, jint count) {
    auto* r = reader(handle);
    if (!r || r->finished || !pcm || offset < 0 || count <= 0 || count > kChunk ||
        offset > env->GetArrayLength(pcm) - count || r->samples > kRate * 30 - count) return false;
    std::array<jshort, kChunk> input{};
    std::array<float, kChunk> data{};
    bool ok = false;
    env->GetShortArrayRegion(pcm, offset, count, input.data());
    if (!env->ExceptionCheck()) {
        for (int i = 0; i < count; ++i) data[i] = input[i] / 32768.0f;
        try {
            r->stream->AcceptWaveform(kRate, data.data(), count);
            r->samples += count;
            ok = true;
        } catch (...) { ok = false; }
    }
    for (int i = 0; i < count; ++i) {
        static_cast<volatile jshort*>(input.data())[i] = 0;
        static_cast<volatile float*>(data.data())[i] = 0;
    }
    return ok;
}

// -1 failed, 0 drained, 1 more work. Stop between decoder steps on cancellation.
extern "C" JNIEXPORT jint JNICALL
Java_dev_zeroinput_ime_localmodel_NcnnDictation_nativeStep(JNIEnv*, jobject, jlong handle, jboolean finish) {
    auto* r = reader(handle);
    if (!r || r->samples == 0 || (finish && r->finished)) return -1;
    try {
        if (finish) {
            static constexpr std::array<float, 5120> silence{};  // Upstream 320 ms right context.
            r->stream->AcceptWaveform(kRate, silence.data(), silence.size());
            r->stream->InputFinished();
            r->finished = true;
        }
        if (!r->recognizer.IsReady(r->stream.get())) return 0;
        r->recognizer.DecodeStream(r->stream.get());
        return 1;
    } catch (...) { return -1; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_zeroinput_ime_localmodel_NcnnDictation_nativeText(JNIEnv* env, jobject, jlong handle) {
    auto* r = reader(handle);
    if (!r || !r->finished) return nullptr;
    try {
        auto result = r->recognizer.GetResult(r->stream.get());
        auto& text = result.text;
        jbyteArray bytes = nullptr;
        if (!text.empty() && text.size() <= 16384) {
            bytes = env->NewByteArray(static_cast<jsize>(text.size()));
            if (bytes) env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()),
                                               reinterpret_cast<const jbyte*>(text.data()));
        }
        for (char& unit : text) static_cast<volatile char&>(unit) = 0;
        return bytes;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_zeroinput_ime_localmodel_NcnnDictation_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reader(handle);
}

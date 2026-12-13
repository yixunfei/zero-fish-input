#include <jni.h>

#include <algorithm>
#include <array>
#include <vector>

#include "kaldi-native-fbank/csrc/feature-fbank.h"
#include "kaldi-native-fbank/csrc/feature-window.h"

namespace {

constexpr int kSampleRate = 16000;
constexpr int kMaxSamples = 30 * kSampleRate;
constexpr int kBins = 80;
constexpr int kVocabulary = 25055;

template <typename T>
void wipe(T *data, size_t count) {
    volatile T *values = data;
    for (size_t i = 0; i < count; ++i) values[i] = 0;
}

struct Scratch {
    std::array<jshort, 400> pcm{};
    std::vector<float> window = std::vector<float>(512);
    std::vector<float> bins;

    ~Scratch() {
        wipe(pcm.data(), pcm.size());
        wipe(window.data(), window.size());
        wipe(bins.data(), bins.size());
    }
};

struct Scores {
    std::vector<float> values;
    ~Scores() { wipe(values.data(), values.size()); }
};

jfloatArray extract(JNIEnv *env, jshortArray audio, jsize sample_count) {
    if (!audio || sample_count < 400 || sample_count > kMaxSamples || sample_count > env->GetArrayLength(audio)) {
        return nullptr;
    }
    knf::FbankOptions options;
    options.frame_opts.samp_freq = kSampleRate;
    options.frame_opts.frame_length_ms = 25;
    options.frame_opts.frame_shift_ms = 10;
    options.frame_opts.window_type = "hamming";
    options.frame_opts.dither = 0;
    options.frame_opts.snip_edges = true;
    options.mel_opts.num_bins = kBins;
    options.mel_opts.low_freq = 20;
    options.mel_opts.high_freq = 0;
    const knf::FeatureWindowFunction window(options.frame_opts);
    knf::FbankComputer computer(options);
    Scratch scratch;
    const int frames = knf::NumFrames(sample_count, options.frame_opts);
    if (frames <= 0 || frames > 3000) return nullptr;
    scratch.bins.resize(frames * kBins);
    for (int index = 0; index < frames; ++index) {
        const jsize offset = static_cast<jsize>(knf::FirstSampleOfFrame(index, options.frame_opts));
        env->GetShortArrayRegion(audio, offset, scratch.pcm.size(), scratch.pcm.data());
        if (env->ExceptionCheck()) return nullptr;
        std::copy(scratch.pcm.begin(), scratch.pcm.end(), scratch.window.begin());
        std::fill(scratch.window.begin() + scratch.pcm.size(), scratch.window.end(), 0.0f);
        knf::ProcessWindow(options.frame_opts, window, scratch.window.data());
        computer.Compute(0.0f, 1.0f, &scratch.window, scratch.bins.data() + index * kBins);
    }
    const jsize count = static_cast<jsize>(scratch.bins.size());
    jfloatArray result = env->NewFloatArray(count);
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, count, scratch.bins.data());
    return result;
}

} // namespace

extern "C" JNIEXPORT jfloatArray JNICALL
Java_dev_zeroinput_ime_localmodel_SenseVoiceFeatures_nativeExtract(JNIEnv *env, jobject,
                                                                 jshortArray audio, jint sample_count) {
    try {
        return extract(env, audio, sample_count);
    } catch (...) {
        return nullptr;
    }
}

// One synchronous ORT run. The Java callback must close the tensor and never retain the view.
extern "C" JNIEXPORT jobject JNICALL
Java_dev_zeroinput_ime_localmodel_SenseVoiceFeatures_nativeWithScores(JNIEnv *env, jobject,
                                                                    jint rows, jobject callback) {
    if (!callback || rows < 5 || rows > 504) return nullptr;
    jclass function = env->FindClass("java/util/function/Function");
    if (!function || !env->IsInstanceOf(callback, function)) return nullptr;
    jmethodID apply = env->GetMethodID(function, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;");
    if (!apply) return nullptr;
    Scores scores;
    try {
        scores.values.resize(static_cast<size_t>(rows) * kVocabulary);
    } catch (...) {
        return nullptr;
    }
    jobject view = env->NewDirectByteBuffer(scores.values.data(), scores.values.size() * sizeof(float));
    if (!view) return nullptr;
    // Stack cleanup also wipes partial output when the callback raises a Java exception.
    return env->CallObjectMethod(callback, apply, view);
}

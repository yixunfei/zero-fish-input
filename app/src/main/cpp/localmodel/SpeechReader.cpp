#include "SpeechReader.h"

#include <jni.h>
#include <sys/stat.h>
#include <vector>
#include <zlib.h>
#include <unistd.h>

namespace speech {
namespace {
extern "C" void* zi_tiny_load(const uint8_t*, size_t, const uint8_t*, size_t);
extern "C" void zi_tiny_free(void*);
extern "C" size_t zi_tiny_decode(const void*, const float*, size_t, uint8_t*, size_t, Stop, void*);

std::unique_ptr<uint8_t[]> expand(int fd, size_t length) {
    const int copy = dup(fd);
    if (copy < 0) return {};
    std::unique_ptr<gzFile_s, decltype(&gzclose)> input(gzdopen(copy, "rb"), gzclose);
    if (!input) {
        close(copy);
        return {};
    }
    auto data = std::make_unique<uint8_t[]>(length);
    if (gzdirect(input.get()) || gzread(input.get(), data.get(), length) != static_cast<int>(length) ||
        gzgetc(input.get()) != -1 || !gzeof(input.get())) return {};
    return data;
}

struct Tiny final : Reader {
    std::unique_ptr<void, decltype(&zi_tiny_free)> models{nullptr, zi_tiny_free};
    size_t decode(const float* pcm, size_t n, Result& out, Stop stop, void* ctx) override {
        return zi_tiny_decode(models.get(), pcm, n, out.data(), out.size(), stop, ctx);
    }
};

struct Call {
    JNIEnv* env;
    jobject owner;
    jmethodID cancelled;
};

bool stopped(void* context) {
    const auto& call = *static_cast<Call*>(context);
    return call.env->ExceptionCheck() || call.env->CallBooleanMethod(call.owner, call.cancelled) ||
           call.env->ExceptionCheck();
}

template<class T>
void wipe(T& values) {
    for (auto& value : values) static_cast<volatile typename T::value_type&>(value) = 0;
}

struct Buffers {
    explicit Buffers(int n) : input(n), samples(n) {}
    std::vector<jshort> input;
    std::vector<float> samples;
    Result output{};
    ~Buffers() { wipe(input); wipe(samples); wipe(output); }
};

std::unique_ptr<Reader> open(JNIEnv* env, jint type, jintArray files) {
    const auto count = env->GetArrayLength(files);
    if (count != (type == 3 ? 4 : 2)) return {};
    std::array<jint, 4> fds{};
    env->GetIntArrayRegion(files, 0, count, fds.data());
    if (env->ExceptionCheck()) return {};
    std::array<std::string, 4> paths;
    for (int i = 0; i < count; ++i) {
        struct stat st{};
        if (fds[i] < 0 || fstat(fds[i], &st) || !S_ISREG(st.st_mode) ||
            st.st_size <= 0 || st.st_size > 240000000) return {};
        paths[i] = "/proc/self/fd/" + std::to_string(fds[i]);
    }
    switch (type) {
        case 1: return openTiny(fds[0], fds[1]);
        case 2: return openOnnx(paths[0], paths[1]);
#ifdef ZI_VERIFY_VOX
        case 3: return openVox(paths);
#endif
        default: return {};
    }
}
} // namespace

std::unique_ptr<Reader> openTiny(int asr, int vad) {
    constexpr size_t graphSize = 49852403;
    constexpr size_t silenceSize = 2204103;
    auto graph = expand(asr, graphSize);
    if (!graph) return {};
    auto silence = expand(vad, silenceSize);
    if (!silence) return {};
    auto reader = std::make_unique<Tiny>();
    reader->models.reset(zi_tiny_load(graph.get(), graphSize, silence.get(), silenceSize));
    if (!reader->models) return {};
    return reader;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_zeroinput_ime_localmodel_SpeechReader_nativeOpen(
        JNIEnv* env, jobject, jint type, jintArray files) {
    if (!files) return 0;
    try {
        return reinterpret_cast<jlong>(open(env, type, files).release());
    } catch (...) { return 0; }
}

// One worker owns the reader. The synchronous cancellation callback only checks its reservation.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_zeroinput_ime_localmodel_SpeechReader_nativeDecode(
        JNIEnv* env, jobject owner, jlong handle, jshortArray data, jint n) {
    if (!handle || !data || n < 1600 || n > kMaxSamples || n > env->GetArrayLength(data)) return nullptr;
    try {
        auto cls = env->GetObjectClass(owner);
        if (!cls) return nullptr;
        Call call{env, owner, env->GetMethodID(cls, "cancelled", "()Z")};
        if (!call.cancelled || stopped(&call)) return nullptr;
        Buffers audio(n);
        env->GetShortArrayRegion(data, 0, n, audio.input.data());
        if (env->ExceptionCheck()) return nullptr;
        for (int i = 0; i < n; ++i) audio.samples[i] = audio.input[i] / 32768.0f;
        auto reader = reinterpret_cast<Reader*>(handle);
        size_t size = reader->decode(audio.samples.data(), n, audio.output, stopped, &call);
        if (!size || size > audio.output.size() || stopped(&call)) return nullptr;
        auto result = env->NewByteArray(static_cast<jsize>(size));
        if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(size),
                                           reinterpret_cast<const jbyte*>(audio.output.data()));
        return result;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_zeroinput_ime_localmodel_SpeechReader_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Reader*>(handle);
}
} // namespace speech

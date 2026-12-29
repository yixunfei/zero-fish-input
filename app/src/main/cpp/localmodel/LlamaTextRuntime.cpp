#include <jni.h>
#include <llama.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <vector>

#ifdef ZI_PUBLIC_TEXT_BENCHMARK
#include <chrono>
#include <optional>
#endif

namespace {

constexpr int kInputTokens = 1536;
constexpr int kOutputTokens = 256;
constexpr int kContextSize = 2048;
constexpr int kBatchSize = 256;
constexpr int kMaxTextBytes = 32768;
// JNI returns the byte count only for complete replies. Zero means failure or cancellation.
constexpr jint kInputLimit = -1;
constexpr jint kOutputLimit = -2;

// The entire prompt is tokenized before the single-sequence context is created.
// Keep the full reply budget without reserving the longest history for every turn.
constexpr int context_capacity(int prompt_tokens) {
    constexpr int block = 512;
    return ((prompt_tokens + kOutputTokens + block - 1) / block) * block;
}

static_assert(context_capacity(1) == 512);
static_assert(context_capacity(256) == 512 && context_capacity(257) == 1024);
static_assert(context_capacity(kInputTokens) == kContextSize);

enum class ReplyStep { Token, End, Limit, Failed };

template <typename Sample>
constexpr ReplyStep sample_reply(Sample sample) {
    for (int index = 0; index < kOutputTokens; ++index) {
        const auto step = sample(index);
        if (step != ReplyStep::Token) return step;
    }
    return ReplyStep::Limit;
}

// An end marker in the final slot is valid. A final text token alone cannot imply completion.
static_assert(sample_reply([](int i) {
    return i == kOutputTokens - 1 ? ReplyStep::End : ReplyStep::Token;
}) == ReplyStep::End);
static_assert(sample_reply([](int i) {
    return i == kOutputTokens ? ReplyStep::End : ReplyStep::Token;
}) == ReplyStep::Limit);
static_assert(sample_reply([](int i) {
    return i == 1 ? ReplyStep::Failed : ReplyStep::Token;
}) == ReplyStep::Failed);

#ifdef ZI_PUBLIC_TEXT_BENCHMARK
using ProbeClock = std::chrono::steady_clock;

jlong probe_nanos(ProbeClock::time_point time) {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(time.time_since_epoch()).count();
}

struct PublicTextTiming {
    ProbeClock::time_point start;
    ProbeClock::time_point loaded;
    ProbeClock::time_point first;
    ProbeClock::time_point last;
    jlong tokens = 0;
    jlong prompt_tokens = 0;
    jlong context_tokens = 0;
    bool completed = false;

    void record_token() {
        last = ProbeClock::now();
        if (tokens++ == 0) first = last;
    }

    std::array<jlong, 7> values() const {
        using std::chrono::duration_cast;
        using std::chrono::nanoseconds;
        return {duration_cast<nanoseconds>(loaded - start).count(),
                duration_cast<nanoseconds>(first - start).count(),
                duration_cast<nanoseconds>(last - first).count(), tokens, prompt_tokens, context_tokens,
                probe_nanos(start)};
    }
};

// Opt-in instrumentation starts and reads this on the same thread as the public fixture.
thread_local std::optional<PublicTextTiming> public_text_timing;
#endif

struct Task {
    std::atomic<bool> cancelled{false};
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, &llama_model_free};
};

bool stopped(void *data) {
    return static_cast<Task *>(data)->cancelled.load(std::memory_order_relaxed);
}

void clear(void *data, size_t bytes) {
    volatile auto *p = static_cast<unsigned char *>(data);
    for (size_t i = 0; i < bytes; ++i) p[i] = 0;
}

template <typename Container>
class Cleared {
public:
    Container value;
    ~Cleared() { clear(value.data(), value.size() * sizeof(typename Container::value_type)); }
};

void no_log(ggml_log_level, const char *, void *) {}

bool copy_bytes(JNIEnv *env, jbyteArray bytes, std::string &result, jsize limit) {
    if (bytes == nullptr) return false;
    const jsize length = env->GetArrayLength(bytes);
    if (length <= 0 || length > limit) return false;
    result.resize(length);
    env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte *>(result.data()));
    return !env->ExceptionCheck();
}

enum class Tokenization { Ready, TooLong, Failed };

Tokenization tokenize(JNIEnv *env, const llama_vocab *vocab, jobjectArray parts, jbooleanArray controls,
              std::vector<llama_token> &tokens, Task *task) {
    if (parts == nullptr || controls == nullptr) return Tokenization::Failed;
    const jsize count = env->GetArrayLength(parts);
    if (count < 1 || count > 32 || env->GetArrayLength(controls) != count) return Tokenization::Failed;
    std::array<jboolean, 32> markers{};
    env->GetBooleanArrayRegion(controls, 0, count, markers.data());
    if (env->ExceptionCheck()) return Tokenization::Failed;
    int input_bytes = 0;
    for (jsize index = 0; index < count; ++index) {
        if (stopped(task)) return Tokenization::Failed;
        Cleared<std::string> part;
        const auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(parts, index));
        if (env->ExceptionCheck()) return Tokenization::Failed;
        const bool copied = copy_bytes(env, bytes, part.value, kMaxTextBytes - input_bytes);
        env->DeleteLocalRef(bytes);
        if (!copied) return Tokenization::Failed;
        input_bytes += static_cast<int>(part.value.size());
        Cleared<std::vector<llama_token>> current;
        const int remaining = kInputTokens - static_cast<int>(tokens.size());
        if (remaining <= 0) return Tokenization::TooLong;
        current.value.resize(remaining);
        const int size = llama_tokenize(vocab, part.value.data(), static_cast<int>(part.value.size()),
            current.value.data(), remaining, false, markers[index] == JNI_TRUE);
        // llama_tokenize reports the negated required size for an undersized buffer.
        if (size < -remaining && size != INT32_MIN) return Tokenization::TooLong;
        if (size < 0 || size > remaining) return Tokenization::Failed;
        tokens.insert(tokens.end(), current.value.begin(), current.value.begin() + size);
    }
    return tokens.empty() ? Tokenization::Failed : Tokenization::Ready;
}

jint generate(JNIEnv *env, Task *task, std::vector<llama_token> &tokens, jbyteArray answer) {
    const llama_vocab *vocab = llama_model_get_vocab(task->model.get());
    auto params = llama_context_default_params();
    params.n_ctx = context_capacity(static_cast<int>(tokens.size()));
    params.n_batch = kBatchSize;
    params.n_ubatch = 128;
    params.n_threads = 2;
    params.n_threads_batch = 2;
    params.abort_callback = stopped;
    params.abort_callback_data = task;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(
        llama_init_from_model(task->model.get(), params), &llama_free);
    if (!context || stopped(task)) return 0;
#ifdef ZI_PUBLIC_TEXT_BENCHMARK
    if (public_text_timing) {
        public_text_timing->prompt_tokens = static_cast<jlong>(tokens.size());
        public_text_timing->context_tokens = llama_n_ctx(context.get());
    }
#endif
    for (size_t start = 0; start < tokens.size(); start += kBatchSize) {
        const int count = static_cast<int>(std::min(tokens.size() - start, static_cast<size_t>(kBatchSize)));
        if (stopped(task) || llama_decode(context.get(), llama_batch_get_one(tokens.data() + start, count)) != 0) {
            return 0;
        }
    }
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), &llama_sampler_free);
    if (!sampler) return 0;
    Cleared<std::string> output;
    output.value.reserve(kMaxTextBytes);
    Cleared<std::array<char, 512>> piece{};
    const auto end = sample_reply([&](int index) {
        if (stopped(task)) return ReplyStep::Failed;
        llama_token token = llama_sampler_sample(sampler.get(), context.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) return ReplyStep::End;
        const int size = llama_token_to_piece(vocab, token, piece.value.data(), piece.value.size(), 0, false);
        if (size < 0) return ReplyStep::Failed;
        if (output.value.size() + static_cast<size_t>(size) > kMaxTextBytes) return ReplyStep::Limit;
        output.value.append(piece.value.data(), static_cast<size_t>(size));
#ifdef ZI_PUBLIC_TEXT_BENCHMARK
        if (public_text_timing) public_text_timing->record_token();
#endif
        if (index + 1 < kOutputTokens && llama_decode(context.get(), llama_batch_get_one(&token, 1)) != 0) {
            return ReplyStep::Failed;
        }
        return ReplyStep::Token;
    });
    if (stopped(task)) return 0;
    if (end == ReplyStep::Limit) return kOutputLimit;
    if (end != ReplyStep::End || output.value.empty()) return 0;
    const jsize size = static_cast<jsize>(output.value.size());
    env->SetByteArrayRegion(answer, 0, size, reinterpret_cast<const jbyte *>(output.value.data()));
    if (env->ExceptionCheck()) return 0;
#ifdef ZI_PUBLIC_TEXT_BENCHMARK
    if (public_text_timing) public_text_timing->completed = true;
#endif
    return size;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_zeroinput_ime_localmodel_LlamaTextRuntime_nativeCreate(JNIEnv *, jobject) {
    return reinterpret_cast<jlong>(new (std::nothrow) Task());
}

extern "C" JNIEXPORT void JNICALL
Java_dev_zeroinput_ime_localmodel_LlamaTextRuntime_nativeCancel(JNIEnv *, jobject, jlong handle) {
    if (auto *task = reinterpret_cast<Task *>(handle)) task->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_zeroinput_ime_localmodel_LlamaTextRuntime_nativeClose(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Task *>(handle);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_zeroinput_ime_localmodel_LlamaTextRuntime_nativeLoad(JNIEnv *env, jobject, jlong handle, jbyteArray path) {
    auto *task = reinterpret_cast<Task *>(handle);
    if (task == nullptr || task->model || stopped(task)) return JNI_FALSE;
    try {
#ifdef ZI_PUBLIC_TEXT_BENCHMARK
        if (public_text_timing) public_text_timing->start = ProbeClock::now();
#endif
        static std::once_flag init;
        std::call_once(init, [] { llama_log_set(no_log, nullptr); llama_backend_init(); });
        std::string file;
        if (!copy_bytes(env, path, file, 4096) || file.find('\0') != std::string::npos) return JNI_FALSE;
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        params.use_mmap = true;
        params.progress_callback = [](float, void *data) { return !stopped(data); };
        params.progress_callback_user_data = task;
        task->model.reset(llama_model_load_from_file(file.c_str(), params));
#ifdef ZI_PUBLIC_TEXT_BENCHMARK
        if (public_text_timing) public_text_timing->loaded = ProbeClock::now();
#endif
        return task->model && !stopped(task) ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

#ifdef ZI_PUBLIC_TEXT_BENCHMARK
// The submitting thread and inference worker must use the same clock origin.
extern "C" JNIEXPORT jlong JNICALL
Java_dev_zeroinput_ime_localmodel_PublicLocalTextTiming_nowNanos(JNIEnv *, jobject) {
    return probe_nanos(ProbeClock::now());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_zeroinput_ime_localmodel_PublicLocalTextTiming_start(JNIEnv *, jobject) {
    if (public_text_timing) return JNI_FALSE;
    public_text_timing.emplace();
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_dev_zeroinput_ime_localmodel_PublicLocalTextTiming_finish(JNIEnv *env, jobject) {
    if (!public_text_timing) return nullptr;
    const auto timing = *public_text_timing;
    public_text_timing.reset();
    if (!timing.completed || timing.tokens == 0) return nullptr;
    const auto values = timing.values();
    auto result = env->NewLongArray(values.size());
    if (result) env->SetLongArrayRegion(result, 0, values.size(), values.data());
    return result;
}
#endif

extern "C" JNIEXPORT jint JNICALL
Java_dev_zeroinput_ime_localmodel_LlamaTextRuntime_nativeGenerate(JNIEnv *env, jobject, jlong handle,
        jobjectArray parts, jbooleanArray controls, jbyteArray answer) {
    auto *task = reinterpret_cast<Task *>(handle);
    if (task == nullptr || !task->model || stopped(task) || !answer || env->GetArrayLength(answer) < kMaxTextBytes) {
        return 0;
    }
    try {
        Cleared<std::vector<llama_token>> tokens;
        tokens.value.reserve(kInputTokens);
        const llama_vocab *vocab = llama_model_get_vocab(task->model.get());
        const auto status = tokenize(env, vocab, parts, controls, tokens.value, task);
        if (status == Tokenization::Failed || stopped(task)) return 0;
        if (status == Tokenization::TooLong) return kInputLimit;
        return generate(env, task, tokens.value, answer);
    } catch (...) {
        return 0;
    }
}

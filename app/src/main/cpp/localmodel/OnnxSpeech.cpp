#include "SpeechReader.h"

#include "sherpa-onnx/csrc/offline-recognizer-sense-voice-impl.h"
#include "sherpa-onnx/csrc/session.h"

// The pinned recognizer has no external rewrite rules, alternate providers or mutable config.
// These are the host hooks normally supplied by the general factory and provider registry.
namespace sherpa_onnx {
OfflineRecognizerImpl::OfflineRecognizerImpl(const OfflineRecognizerConfig& config) : config_(config) {
    if (!config.rule_fsts.empty() || !config.rule_fars.empty() || !config.hr.lexicon.empty())
        throw std::invalid_argument("Unsupported rules");
}
void OfflineRecognizerImpl::SetConfig(const OfflineRecognizerConfig&) {
    throw std::logic_error("Fixed configuration");
}
std::string OfflineRecognizerImpl::ApplyInverseTextNormalization(std::string text) const { return text; }
std::string OfflineRecognizerImpl::ApplyHomophoneReplacer(std::string text) const { return text; }

Ort::SessionOptions GetSessionOptionsImpl(int32_t threads, const std::string& provider, const ProviderConfig*) {
    if (threads != 1 || provider != "cpu") throw std::invalid_argument("Unsupported provider");
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(1);
    options.SetInterOpNumThreads(1);
    options.SetLogSeverityLevel(ORT_LOGGING_LEVEL_FATAL);
    options.DisableCpuMemArena();
    options.DisableMemPattern();
    return options;
}
} // namespace sherpa_onnx

namespace speech {
namespace {
class Onnx final : public Reader {
public:
    explicit Onnx(const sherpa_onnx::OfflineRecognizerConfig& config) : recognizer(config) {}

    size_t decode(const float* pcm, size_t count, Result& output, Stop stopped, void* context) override {
        auto stream = recognizer.CreateStream();
        if (!stream || stopped(context)) return 0;
        stream->AcceptWaveform(16000, pcm, static_cast<int32_t>(count));
        if (stopped(context)) return 0;
        auto* item = stream.get();
        recognizer.DecodeStreams(&item, 1);
        const auto& text = stream->GetResult().text;
        if (stopped(context) || text.size() > output.size()) return 0;
        std::copy(text.begin(), text.end(), output.begin());
        return text.size();
    }

private:
    sherpa_onnx::OfflineRecognizerSenseVoiceImpl recognizer;
};
} // namespace

std::unique_ptr<Reader> openOnnx(const std::string& model, const std::string& tokens) {
    sherpa_onnx::OfflineRecognizerConfig config{};
    auto& settings = config.model_config;
    settings.tokens = tokens;
    settings.sense_voice.model = model;
    settings.sense_voice.use_itn = true;
    settings.num_threads = 1;
    settings.provider = "cpu";
    return std::make_unique<Onnx>(config);
}
} // namespace speech

#include "SpeechReader.h"

#include <algorithm>
#include <cstring>
#include "sherpa-mnn/c-api/c-api.h"

namespace speech {
namespace {
template<class T, auto Destroy>
using Owned = std::unique_ptr<const T, decltype(Destroy)>;

struct Vox final : Reader {
    Owned<SherpaMnnOnlineRecognizer, SherpaMnnDestroyOnlineRecognizer> recognizer{
        nullptr, SherpaMnnDestroyOnlineRecognizer};

    size_t decode(const float* pcm, size_t count, Result& output, Stop stopped, void* context) override {
        auto* model = recognizer.get();
        Owned<SherpaMnnOnlineStream, SherpaMnnDestroyOnlineStream> stream{
            SherpaMnnCreateOnlineStream(model), SherpaMnnDestroyOnlineStream};
        if (!stream) return 0;
        static constexpr std::array<float, 5120> tail{};
        int remaining = 1024;
        for (size_t start = 0; start < count; start += 1600) {
            if (stopped(context)) return 0;
            auto n = std::min<size_t>(1600, count - start);
            SherpaMnnOnlineStreamAcceptWaveform(stream.get(), 16000, pcm + start, static_cast<int>(n));
            if (start + n == count) {
                SherpaMnnOnlineStreamAcceptWaveform(stream.get(), 16000, tail.data(), tail.size());
                SherpaMnnOnlineStreamInputFinished(stream.get());
            }
            while (SherpaMnnIsOnlineStreamReady(model, stream.get())) {
                if (--remaining < 0 || stopped(context)) return 0;
                SherpaMnnDecodeOnlineStream(model, stream.get());
            }
        }
        Owned<SherpaMnnOnlineRecognizerResult, SherpaMnnDestroyOnlineRecognizerResult> result{
            SherpaMnnGetOnlineStreamResult(model, stream.get()), SherpaMnnDestroyOnlineRecognizerResult};
        if (!result || !result->text || stopped(context)) return 0;
        auto length = strnlen(result->text, output.size() + 1);
        if (length > output.size()) return 0;
        std::copy_n(result->text, length, output.begin());
        return length;
    }
};
} // namespace

std::unique_ptr<Reader> openVox(const std::array<std::string, 4>& files) {
    SherpaMnnOnlineRecognizerConfig config{};
    config.feat_config.sample_rate = 16000;
    config.feat_config.feature_dim = 80;
    config.model_config.transducer.encoder = files[0].c_str();
    config.model_config.transducer.decoder = files[1].c_str();
    config.model_config.transducer.joiner = files[2].c_str();
    config.model_config.tokens = files[3].c_str();
    config.model_config.num_threads = 1;
    config.model_config.provider = "cpu";
    config.model_config.model_type = "zipformer";
    config.decoding_method = "greedy_search";
    auto reader = std::make_unique<Vox>();
    reader->recognizer.reset(SherpaMnnCreateOnlineRecognizer(&config));
    if (!reader->recognizer) return {};
    return reader;
}
} // namespace speech

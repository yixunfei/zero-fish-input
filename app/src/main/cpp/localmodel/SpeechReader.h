#pragma once

#include <array>
#include <cstdint>
#include <memory>
#include <string>

namespace speech {
constexpr size_t kMaxSamples = 16000 * 30;
using Result = std::array<uint8_t, 16384>;
using Stop = bool (*)(void*);

class Reader {
public:
    virtual ~Reader() = default;
    virtual size_t decode(const float* pcm, size_t count, Result& output, Stop stopped, void* context) = 0;
};

std::unique_ptr<Reader> openTiny(int asr, int vad);
std::unique_ptr<Reader> openOnnx(const std::string& model, const std::string& tokens);
#ifdef ZI_VERIFY_VOX
std::unique_ptr<Reader> openVox(const std::array<std::string, 4>& files);
#endif
} // namespace speech

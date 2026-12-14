// Host-controlled generation and replay of public Qwen3-0.6B test vectors. Not linked into the app.
#include <llama.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <iostream>
#include <limits>
#include <memory>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>

namespace {
constexpr int context_tokens = 2048;
constexpr int candidates = 64;
constexpr char hex_digits[] = "0123456789abcdef";

std::string to_hex(std::string_view bytes) {
    std::string result;
    for (unsigned char byte : bytes) {
        result += hex_digits[byte >> 4];
        result += hex_digits[byte & 15];
    }
    return result;
}

bool from_hex(std::string_view hex, std::string &result) {
    if (hex.size() % 2 != 0 || hex.size() > 32768) return false;
    for (std::size_t index = 0; index < hex.size(); index += 2) {
        const std::string_view digits(hex_digits);
        const auto high = digits.find(hex[index]);
        const auto low = digits.find(hex[index + 1]);
        if (high == digits.npos || low == digits.npos) return false;
        result += static_cast<char>((high << 4) | low);
    }
    return true;
}

bool read_tokens(std::istream &input, const llama_vocab *vocab, std::vector<llama_token> &tokens) {
    const auto size = llama_vocab_n_tokens(vocab);
    while (input >> std::ws && !input.eof()) {
        llama_token id;
        if (!(input >> id)) return false;
        if (id < 0 || id >= size || tokens.size() >= context_tokens) return false;
        tokens.push_back(id);
    }
    return input.eof() && !tokens.empty();
}

bool print_tokens(const llama_vocab *vocab, std::string_view input, bool special = false) {
    std::string raw;
    if (!from_hex(input, raw)) return false;
    std::array<llama_token, context_tokens> tokens{};
    const auto count = llama_tokenize(vocab, raw.data(), static_cast<int>(raw.size()), tokens.data(),
        context_tokens, false, special);
    if (count < 0) return false;
    std::cout << "OK";
    for (int i = 0; i < count; ++i) std::cout << ' ' << tokens[i];
    return true;
}

bool print_text(const llama_vocab *vocab, const std::vector<llama_token> &tokens) {
    std::string value;
    std::array<char, 512> piece{};
    for (auto token : tokens) {
        const int length = llama_token_to_piece(vocab, token, piece.data(), static_cast<int>(piece.size()), 0, false);
        if (length < 0) return false;
        if (value.size() + static_cast<std::size_t>(length) > 16384) return false;
        value.append(piece.data(), static_cast<std::size_t>(length));
    }
    std::cout << "OK " << to_hex(value);
    return true;
}

class Predictor {
public:
    Predictor(llama_context *context, const llama_vocab *vocab) : context_(context), vocab_(vocab) {}

    // The trial may declare its immutable public role/style tokens once, before any decoding.
    bool set_prefix(std::vector<llama_token> tokens) {
        if (started_ || !fixed_.empty() || tokens.empty() || tokens.size() > 32) return false;
        fixed_.swap(tokens);
        std::cout << "OK " << fixed_.size();
        return true;
    }

    bool print_next(std::vector<llama_token> &tokens) {
        if (tokens.empty() || tokens.size() >= context_tokens) return false;
        // Only a literal one-token append can retain the current answer.
        const bool append = !previous_.empty() && tokens.size() == previous_.size() + 1
            && std::equal(previous_.begin(), previous_.end(), tokens.begin());
        const int count = static_cast<int>(tokens.size());
        int begin = append ? count - 1 : start_section(tokens, count - 1);
        if (begin < 0) return false;
        while (begin < count) {
            const int length = std::min(32 - begin % 32, count - begin);
            auto batch = llama_batch_get_one(tokens.data() + begin, length);
            if (llama_decode(context_, batch) != 0) return false;
            begin += length;
        }
        previous_.swap(tokens);
        return print_logits(llama_get_logits_ith(context_, -1));
    }

    bool print_replay(std::vector<llama_token> &tokens, std::string_view mode, int first_row) {
        if (tokens.empty() || tokens.size() >= context_tokens || first_row < 0
                || static_cast<std::size_t>(first_row) >= tokens.size()) return false;
        if (mode != "batch32") return false;
        previous_.clear();
        const auto started = std::chrono::steady_clock::now();
        const int count = static_cast<int>(tokens.size());
        int begin = start_section(tokens, first_row);
        if (begin < 0) return false;
        while (begin < count) {
            const int length = std::min(32 - begin % 32, count - begin);
            std::array<int8_t, 32> requested{};
            for (int index = 0; index < length; ++index) requested[index] = begin + index >= first_row;
            auto batch = llama_batch_get_one(tokens.data() + begin, length);
            batch.logits = requested.data();
            if (llama_decode(context_, batch) != 0) return false;
            for (int index = 0; index < length; ++index) {
                if (!requested[index]) continue;
                std::cout << "ROW " << (begin + index) << ' ';
                if (!print_logits(llama_get_logits_ith(context_, index))) return false;
                std::cout << '\n';
            }
            begin += length;
        }
        const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
        if (fixed_.empty()) llama_memory_clear(llama_get_memory(context_), true);
        std::cout << "DONE " << elapsed;
        return true;
    }

private:
    int start_section(const std::vector<llama_token> &tokens, int first_row) {
        const int keep = static_cast<int>(fixed_.size());
        if (keep > first_row || !std::equal(fixed_.begin(), fixed_.end(), tokens.begin())) return -1;
        const auto memory = llama_get_memory(context_);
        if (!started_ || keep == 0) {
            llama_memory_clear(memory, true);
            started_ = true;
            return 0;
        }
        // Never retain a previous question or answer. Preserve absolute positions
        // and original batch boundaries for all tokens after the common prefix.
        if (!llama_memory_seq_rm(memory, 0, keep, -1) ||
                llama_memory_seq_pos_min(memory, 0) != 0 ||
                llama_memory_seq_pos_max(memory, 0) != keep - 1) return -1;
        return keep;
    }

    bool print_logits(const float *logits) {
        if (!logits) return false;
        using Choice = std::pair<int, llama_token>;
        std::vector<Choice> options;
        int best_end = std::numeric_limits<int>::min();
        for (llama_token token = 0; token < llama_vocab_n_tokens(vocab_); ++token) {
            if (!std::isfinite(logits[token]) || std::abs(logits[token]) > 1024) continue;
            const auto bin = static_cast<int>(std::lround(logits[token] * 16.0));
            if (llama_vocab_is_eog(vocab_, token)) {
                best_end = std::max(best_end, bin);
                continue;
            }
            if (llama_vocab_is_control(vocab_, token)) continue;
            options.emplace_back(-bin, token);
        }
        if (options.size() < candidates) return false;
        std::partial_sort(options.begin(), options.begin() + candidates, options.end());
        std::cout << "OK";
        std::cout << " end=" << (best_end >= -options.front().first);
        for (int i = 0; i < candidates; ++i) {
            std::cout << ' ' << options[i].second << '=' << (options.front().first - options[i].first);
        }
        return true;
    }

    llama_context *context_;
    const llama_vocab *vocab_;
    std::vector<llama_token> previous_;
    std::vector<llama_token> fixed_;
    bool started_ = false;
};
}

int main(int argc, char **argv) {
#if defined(__ANDROID__)
    constexpr bool parallel_replay = false;
#else
    const bool parallel_replay = argc == 3 && std::string_view(argv[2]) == "--replay-four";
#endif
    if (argc != 2 && !parallel_replay) return 2;
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(argv[1], model_params), llama_model_free);
    if (!model) return 3;
    auto params = llama_context_default_params();
    params.n_ctx = context_tokens;
    params.n_batch = params.n_ubatch = 128;
    // The host comparison changes only the number of workers evaluating a batch.
    // Keep single-token evaluation and the default probe on the frozen reference path.
    params.n_threads = 1;
    params.n_threads_batch = parallel_replay ? 4 : 1;
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
    params.type_k = params.type_v = GGML_TYPE_F32;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), params), llama_free);
    if (!context) return 4;
    const auto *vocab = llama_model_get_vocab(model.get());
    Predictor predictor(context.get(), vocab);
    std::array<char, 32772> buffer{};
    while (std::cin.getline(buffer.data(), buffer.size())) {
        if (std::cin.eof()) return 10;
        const std::string_view line(buffer.data(), static_cast<std::size_t>(std::cin.gcount() - 1));
        if (line == "Q") return 0;
        if (line.size() < 3 || line[1] != ' ' || line.find('\0') != line.npos) return 5;
        const auto body = line.substr(2);
        if (line[0] == 'T' || line[0] == 'S') {
            if (!print_tokens(vocab, body, line[0] == 'S')) return 6;
        } else if (line[0] == 'B' || line[0] == 'R' || line[0] == 'P' || line[0] == 'F') {
            std::istringstream input{std::string(body)};
            std::vector<llama_token> tokens;
            if (line[0] == 'F') {
                if (parallel_replay || !read_tokens(input, vocab, tokens) ||
                        !predictor.set_prefix(std::move(tokens))) return 8;
            } else if (line[0] == 'R') {
                if (!read_tokens(input, vocab, tokens) || !print_text(vocab, tokens)) return 7;
            } else if (line[0] == 'P') {
                if (parallel_replay) return 8;
                if (!read_tokens(input, vocab, tokens) || !predictor.print_next(tokens)) return 8;
            } else {
                std::string mode;
                int first_row = 0;
                if (!(input >> mode >> first_row) || !read_tokens(input, vocab, tokens)
                        || !predictor.print_replay(tokens, mode, first_row)) return 8;
            }
        } else return 9;
        std::cout << '\n' << std::flush;
    }
    return 10;
}

#pragma once

#include <cstdint>
#include <cstring>

namespace {
void reference_dot(int n, float *result, const float *x, const float *y, int rows) {
    GGML_ASSERT(rows == 1);
    double sum = 0.0;
    for (int i = 0; i < n; ++i) {
        sum += static_cast<double>(x[i]) * static_cast<double>(y[i]);
    }
    *result = static_cast<float>(sum);
}

// Reduce the exponent to a half-ln(2) interval before the fixed degree expansion.
static double zi_exp_nonpositive(float value) {
    GGML_ASSERT(value <= 0.0f);
    if (value <= -104.0f) return 0.0;
    constexpr double ln2 = 0x1.62e42fefa39efp-1;
    constexpr double inv_ln2 = 0x1.71547652b82fep+0;
    const int exponent = static_cast<int>(static_cast<double>(value) * inv_ln2 - 0.5);
    const double residual = static_cast<double>(value) - exponent * ln2;
    double term = 1.0;
    double sum = 1.0;
    for (int power = 1; power <= 14; ++power) {
        term = term * residual / power;
        sum += term;
    }
    const uint64_t scale_bits = static_cast<uint64_t>(exponent + 1023) << 52;
    double scale;
    std::memcpy(&scale, &scale_bits, sizeof(scale));
    return sum * scale;
}

static float zi_silu(float input) {
    const double value = input;
    const double decay = zi_exp_nonpositive(input >= 0.0f ? -input : input);
    const double numerator = value >= 0.0 ? value : value * decay;
    return static_cast<float>(numerator / (1.0 + decay));
}

void reference_silu(int n, float *y, const float *x, const float *gate) {
    for (int i = 0; i < n; ++i) {
        const float activated = zi_silu(x[i]);
        y[i] = gate ? activated * gate[i] : activated;
    }
}

double reference_softmax(int n, float *y, const float *x, float maximum) {
    double sum = 0.0;
    for (int i = 0; i < n; ++i) {
        y[i] = static_cast<float>(zi_exp_nonpositive(x[i] - maximum));
        sum += y[i];
    }
    return sum;
}
}

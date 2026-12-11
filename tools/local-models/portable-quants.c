/* Link only into the public ARM64 carrier reference probe. */
#include "quants.h"

#define PORTABLE_DOT(symbol)                                                        \
    void __wrap_##symbol(int length, float *result, size_t stride,                   \
                         const void *left, size_t left_stride,                      \
                         const void *right, size_t right_stride, int rows) {         \
        symbol##_generic(length, result, stride, left, left_stride,                 \
                         right, right_stride, rows);                               \
    }

#define PORTABLE_QUANTIZE(symbol)                                                   \
    void __wrap_##symbol(const float *input, void *output, int64_t length) {          \
        symbol##_generic(input, output, length);                                    \
    }

PORTABLE_DOT(ggml_vec_dot_q4_K_q8_K)
PORTABLE_DOT(ggml_vec_dot_q6_K_q8_K)
PORTABLE_QUANTIZE(quantize_row_q8_K)

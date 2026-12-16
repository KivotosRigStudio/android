#include <jni.h>
#include <algorithm>
#include <cstdint>
#include "astc/astc.h"

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_kivotos_studio_AstcDecoder_decode(JNIEnv *env, jobject, jobject source,
        jint width, jint height, jint block, jobject target) {
    if (width <= 0 || height <= 0 || width > 32768 || height > 32768 ||
        (block != 4 && block != 5 && block != 6 && block != 8 && block != 10 && block != 12)) return JNI_FALSE;
    const int64_t cells = int64_t((width + block - 1) / block) * ((height + block - 1) / block);
    const int64_t pixels = int64_t(width) * height;
    if (env->GetDirectBufferCapacity(source) < cells * 16 ||
        env->GetDirectBufferCapacity(target) < pixels * 4) return JNI_FALSE;
    auto input = static_cast<const uint8_t *>(env->GetDirectBufferAddress(source));
    auto output = static_cast<uint32_t *>(env->GetDirectBufferAddress(target));
    if (!input || !output || !decode_astc(input, width, height, block, block, output)) return JNI_FALSE;
    auto rgba = reinterpret_cast<uint8_t *>(output);
    for (int64_t i = 0; i < pixels; ++i) std::swap(rgba[4*i], rgba[4*i + 2]);
    return JNI_TRUE;
}

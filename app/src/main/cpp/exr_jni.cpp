// OpenEXR 解码（tinyexr + zlib）
//
// 内存策略：8K EXR 整幅解成 float RGBA 需要 ~700MB，会把进程撑爆。
// 这里用 **HALF（16bit）** 解码，并在 native 侧立刻按目标宽度降采样，
// 只把小图回传给 Kotlin（峰值约为原来的 1/2~1/4，且不复制大数组）。

#include <jni.h>
#include <android/log.h>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#define TINYEXR_USE_MINIZ 0
#include <zlib.h>
#define TINYEXR_IMPLEMENTATION
#include "tinyexr.h"

#define LOG_TAG "YingCeExr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/** IEEE half → float */
static inline float halfToFloat(unsigned short h) {
    unsigned int sign = (h >> 15) & 0x1u;
    unsigned int exp = (h >> 10) & 0x1Fu;
    unsigned int mant = h & 0x3FFu;
    float value;
    if (exp == 0) {
        value = (mant == 0) ? 0.0f : ldexpf((float) mant, -24);
    } else if (exp == 31) {
        value = (mant == 0) ? INFINITY : NAN;
    } else {
        value = ldexpf((float) (mant | 0x400u), (int) exp - 25);
    }
    return sign ? -value : value;
}

static jobject makeResult(JNIEnv *env, int w, int h, jfloatArray rgb, const char *error) {
    jclass intCls = env->FindClass("java/lang/Integer");
    jmethodID intCtor = env->GetMethodID(intCls, "<init>", "(I)V");
    jobjectArray result = env->NewObjectArray(4, env->FindClass("java/lang/Object"), nullptr);
    env->SetObjectArrayElement(result, 0, env->NewObject(intCls, intCtor, w));
    env->SetObjectArrayElement(result, 1, env->NewObject(intCls, intCtor, h));
    env->SetObjectArrayElement(result, 2, rgb);
    env->SetObjectArrayElement(result, 3, env->NewStringUTF(error));
    return result;
}

extern "C" {

/**
 * 解码 EXR 并按 targetWidth 降采样。
 * 返回 Object[]{ width:Int, height:Int, rgb:FloatArray(线性，已降采样), error:String }
 */
JNIEXPORT jobjectArray JNICALL
Java_com_yingce_gallery_format_ExrDecoder_nativeDecode(JNIEnv *env, jobject /*thiz*/, jstring path, jint targetWidth) {
    const char *cpath = env->GetStringUTFChars(path, nullptr);
    if (cpath == nullptr) {
        return (jobjectArray) makeResult(env, 0, 0, env->NewFloatArray(0), "bad path");
    }

    EXRVersion version;
    int vret = ParseEXRVersionFromFile(&version, cpath);
    if (vret != TINYEXR_SUCCESS) {
        env->ReleaseStringUTFChars(path, cpath);
        return (jobjectArray) makeResult(env, 0, 0, env->NewFloatArray(0), "不是有效的 EXR 文件");
    }

    EXRHeader header;
    InitEXRHeader(&header);

    const char *err = nullptr;
    int ret = ParseEXRHeaderFromFile(&header, &version, cpath, &err);
    if (ret != TINYEXR_SUCCESS) {
        std::string msg = err ? err : "header parse failed";
        if (err) FreeEXRErrorMessage(err);
        env->ReleaseStringUTFChars(path, cpath);
        LOGE("header: %s", msg.c_str());
        return (jobjectArray) makeResult(env, 0, 0, env->NewFloatArray(0), msg.c_str());
    }

    // 请求半精度：省一半内存
    for (int i = 0; i < header.num_channels; ++i) {
        header.requested_pixel_types[i] = TINYEXR_PIXELTYPE_HALF;
    }

    EXRImage image;
    InitEXRImage(&image);
    ret = LoadEXRImageFromFile(&image, &header, cpath, &err);
    env->ReleaseStringUTFChars(path, cpath);
    if (ret != TINYEXR_SUCCESS) {
        std::string msg = err ? err : "image load failed";
        if (err) FreeEXRErrorMessage(err);
        FreeEXRHeader(&header);
        LOGE("image: %s", msg.c_str());
        return (jobjectArray) makeResult(env, 0, 0, env->NewFloatArray(0), msg.c_str());
    }

    const int w = image.width;
    const int h = image.height;
    if (w <= 0 || h <= 0) {
        FreeEXRImage(&image);
        FreeEXRHeader(&header);
        return (jobjectArray) makeResult(env, 0, 0, env->NewFloatArray(0), "empty image");
    }

    // 找 R/G/B 通道下标（没有就退回通道 0）
    int ciR = -1, ciG = -1, ciB = -1;
    for (int i = 0; i < header.num_channels; ++i) {
        const char *name = header.channels[i].name;
        if (strcmp(name, "R") == 0) ciR = i;
        else if (strcmp(name, "G") == 0) ciG = i;
        else if (strcmp(name, "B") == 0) ciB = i;
    }
    if (ciR < 0 && header.num_channels > 0) ciR = 0;
    if (ciG < 0) ciG = ciR;
    if (ciB < 0) ciB = ciR;

    const double scale = (targetWidth > 0 && w > targetWidth) ? (double) w / targetWidth : 1.0;
    const int outW = (int) (w / scale);
    const int outH = (int) (h / scale);
    const int n = outW * outH;

    std::vector<float> out((size_t) n * 3, 0.0f);
    const unsigned short *chR = reinterpret_cast<const unsigned short *>(image.images[ciR]);
    const unsigned short *chG = reinterpret_cast<const unsigned short *>(image.images[ciG]);
    const unsigned short *chB = reinterpret_cast<const unsigned short *>(image.images[ciB]);

    for (int oy = 0; oy < outH; ++oy) {
        int sy = (int) (oy * scale);
        if (sy >= h) sy = h - 1;
        for (int ox = 0; ox < outW; ++ox) {
            int sx = (int) (ox * scale);
            if (sx >= w) sx = w - 1;
            const size_t si = (size_t) sy * w + sx;
            const size_t di = ((size_t) oy * outW + ox) * 3;
            out[di + 0] = halfToFloat(chR[si]);
            out[di + 1] = halfToFloat(chG[si]);
            out[di + 2] = halfToFloat(chB[si]);
        }
    }

    FreeEXRImage(&image);
    FreeEXRHeader(&header);

    jfloatArray rgb = env->NewFloatArray((jsize) out.size());
    env->SetFloatArrayRegion(rgb, 0, (jsize) out.size(), out.data());
    return (jobjectArray) makeResult(env, outW, outH, rgb, "");
}

}  // extern "C"

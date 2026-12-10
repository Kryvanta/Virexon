// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <android/bitmap.h>

#ifdef __ARM_NEON
#include <arm_neon.h>
#endif

static void decode_bgrx_span(const uint32_t *src, uint32_t *dst, int count) {
    int i = 0;
#ifdef __ARM_NEON
    const uint32x4_t alpha_mask = vdupq_n_u32(0xff000000u);
    for (; i + 8 <= count; i += 8) {
        uint32x4_t v0 = vld1q_u32(src + i);
        uint32x4_t v1 = vld1q_u32(src + i + 4);
        vst1q_u32(dst + i, vorrq_u32(v0, alpha_mask));
        vst1q_u32(dst + i + 4, vorrq_u32(v1, alpha_mask));
    }
    for (; i + 4 <= count; i += 4) {
        uint32x4_t v0 = vld1q_u32(src + i);
        vst1q_u32(dst + i, vorrq_u32(v0, alpha_mask));
    }
#endif
    for (; i < count; i++) {
        dst[i] = src[i] | 0xff000000u;
    }
}

static void argb_to_rgba_span(const uint32_t *src, uint8_t *dst, int count) {
    int i = 0;
#ifdef __ARM_NEON
    const uint8x16_t opaque = vdupq_n_u8(0xff);
    const uint8_t *src_bytes = (const uint8_t *)src;
    for (; i + 16 <= count; i += 16) {
        uint8x16x4_t px = vld4q_u8(src_bytes + (size_t)i * 4);
        uint8x16_t blue = px.val[0];
        px.val[0] = px.val[2]; /* R */
        px.val[2] = blue;      /* B */
        px.val[3] = opaque;    /* A */
        vst4q_u8(dst + (size_t)i * 4, px);
    }
#endif
    for (; i < count; i++) {
        uint32_t argb = src[i];
        uint32_t *out = (uint32_t *)(dst + (size_t)i * 4);
        *out = 0xff000000u
                | ((argb & 0x00ff0000u) >> 16)
                | (argb & 0x0000ff00u)
                | ((argb & 0x000000ffu) << 16);
    }
}

JNIEXPORT jboolean JNICALL
Java_dev_kryvanta_virexon_vm_RfbVncClient_nativeDecodeRawBgrxRect(
        JNIEnv *env,
        jclass clazz,
        jbyteArray srcBytes,
        jint rx,
        jint ry,
        jint rw,
        jint rh,
        jintArray dstPixels,
        jint fbWidth,
        jint fbHeight
) {
    (void)clazz;
    if (!srcBytes || !dstPixels || rw <= 0 || rh <= 0 || fbWidth <= 0 || fbHeight <= 0) {
        return JNI_FALSE;
    }

    int64_t requiredBytes = (int64_t)rw * (int64_t)rh * 4LL;
    int64_t fbPixels = (int64_t)fbWidth * (int64_t)fbHeight;
    if (requiredBytes <= 0 || requiredBytes > INT32_MAX || fbPixels <= 0) {
        return JNI_FALSE;
    }

    if ((*env)->GetArrayLength(env, srcBytes) < requiredBytes ||
        (*env)->GetArrayLength(env, dstPixels) < fbPixels) {
        return JNI_FALSE;
    }

    int rowStart = ry < 0 ? -ry : 0;
    int rowEnd = rh < (fbHeight - ry) ? rh : (fbHeight - ry);
    int colStart = rx < 0 ? -rx : 0;
    int colEnd = rw < (fbWidth - rx) ? rw : (fbWidth - rx);
    if (rowStart >= rowEnd || colStart >= colEnd) {
        return JNI_TRUE;
    }

    jbyte *srcPtr = (*env)->GetPrimitiveArrayCritical(env, srcBytes, NULL);
    if (!srcPtr) {
        return JNI_FALSE;
    }
    jint *dstPtr = (*env)->GetPrimitiveArrayCritical(env, dstPixels, NULL);
    if (!dstPtr) {
        (*env)->ReleasePrimitiveArrayCritical(env, srcBytes, srcPtr, JNI_ABORT);
        return JNI_FALSE;
    }

    const uint32_t *src = (const uint32_t *)srcPtr;
    uint32_t *dst = (uint32_t *)dstPtr;

    if (rx == 0 && rw == fbWidth && rowStart == 0 && rowEnd == rh && colStart == 0 && colEnd == rw) {
        decode_bgrx_span(src, dst + (size_t)ry * (size_t)fbWidth, rw * rh);
    } else {
        int copyCols = colEnd - colStart;
        for (int row = rowStart; row < rowEnd; row++) {
            const uint32_t *srcRow = src + (size_t)row * (size_t)rw + (size_t)colStart;
            uint32_t *dstRow = dst + (size_t)(ry + row) * (size_t)fbWidth + (size_t)(rx + colStart);
            decode_bgrx_span(srcRow, dstRow, copyCols);
        }
    }

    (*env)->ReleasePrimitiveArrayCritical(env, dstPixels, dstPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, srcBytes, srcPtr, JNI_ABORT);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_dev_kryvanta_virexon_vm_RfbVncClient_nativeBlitArgbToBitmap(
        JNIEnv *env,
        jclass clazz,
        jintArray srcPixels,
        jint fbWidth,
        jint fbHeight,
        jint dirtyX,
        jint dirtyY,
        jint dirtyW,
        jint dirtyH,
        jobject dstBitmap
) {
    (void)clazz;
    if (!srcPixels || !dstBitmap || fbWidth <= 0 || fbHeight <= 0 || dirtyW <= 0 || dirtyH <= 0) {
        return JNI_FALSE;
    }
    if (dirtyX < 0 || dirtyY < 0 || dirtyX + dirtyW > fbWidth || dirtyY + dirtyH > fbHeight) {
        return JNI_FALSE;
    }

    int64_t fbPixels = (int64_t)fbWidth * (int64_t)fbHeight;
    if (fbPixels <= 0 || (*env)->GetArrayLength(env, srcPixels) < fbPixels) {
        return JNI_FALSE;
    }

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, dstBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width != (uint32_t)fbWidth ||
        info.height != (uint32_t)fbHeight ||
        info.stride < (uint32_t)fbWidth * 4u) {
        return JNI_FALSE;
    }

    void *bitmapPixels = NULL;
    if (AndroidBitmap_lockPixels(env, dstBitmap, &bitmapPixels) != ANDROID_BITMAP_RESULT_SUCCESS || !bitmapPixels) {
        return JNI_FALSE;
    }

    jint *srcPtr = (*env)->GetPrimitiveArrayCritical(env, srcPixels, NULL);
    if (!srcPtr) {
        AndroidBitmap_unlockPixels(env, dstBitmap);
        return JNI_FALSE;
    }

    const uint32_t *src = (const uint32_t *)srcPtr;
    uint8_t *dstBase = (uint8_t *)bitmapPixels;
    for (int row = 0; row < dirtyH; row++) {
        int y = dirtyY + row;
        const uint32_t *srcRow = src + (size_t)y * (size_t)fbWidth + (size_t)dirtyX;
        uint8_t *dstRow = dstBase + (size_t)y * info.stride + (size_t)dirtyX * 4u;
        argb_to_rgba_span(srcRow, dstRow, dirtyW);
    }

    (*env)->ReleasePrimitiveArrayCritical(env, srcPixels, srcPtr, JNI_ABORT);
    AndroidBitmap_unlockPixels(env, dstBitmap);
    return JNI_TRUE;
}

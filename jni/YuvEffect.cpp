/******************************************************************
 *
 *Copyright (C) 2012  Amlogic, Inc.
 *
 *Licensed under the Apache License, Version 2.0 (the "License");
 *you may not use this file except in compliance with the License.
 *You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *Unless required by applicable law or agreed to in writing, software
 *distributed under the License is distributed on an "AS IS" BASIS,
 *WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *See the License for the specific language governing permissions and
 *limitations under the License.
 ******************************************************************/

#include "YuvEffect.h"
#include "YUVTransformer.h"
#include "Debug.h"
#include <utils/Log.h>
#include <ui/GraphicBufferMapper.h>
#include <ui/Rect.h>
#include <android/native_window.h>
#include <cmath>
#include <cstring>
#include "android-base/parseint.h"
#include "android-base/properties.h"
#include <algorithm>
#include <cmath>
#include <string>
#include <errno.h>
#include <unistd.h>

extern int am_gralloc_get_aligned_height(const native_handle_t * hnd);
extern bool am_gralloc_set_uvm_buf_usage(const native_handle_t * hnd, int usage);


using namespace android;

#undef LOG_TAG
#define LOG_TAG "YuvEffect"

#define Y_PIXEL_BLACK 0x10
#define UV_PIXEL_BLACK 0x80
#define DUM_DIR_BASE "/sdcard/DCIM/ImageDump/"
#define CLAMP(x, min, max) ((x) < (min) ? (min) : ((x) > (max) ? (max) : (x)))

YuvEffect::YuvEffect(android::sp<YUVTransformer> transformer) {
    mTransformer = transformer;
}

void YuvEffect::setWindow(sp<ANativeWindow> win, int osdW, int osdH, int frameW, int frameH) {
    mWindow = win;
    mOsdW = osdW;
    mOsdH = osdH;
    mFrameW = frameW;
    mFrameH = frameH;
    mSoftTransformMode = android::base::GetBoolProperty(std::string("debug.image.yuv.soft"), false);
}

inline int YuvEffect::rotationToHalTransform(int rotationDegrees) {
    int rot = ((rotationDegrees / 90) % 4 + 4) % 4;
    switch (rot) {
        case 1: return NATIVE_WINDOW_TRANSFORM_ROT_90;
        case 2: return NATIVE_WINDOW_TRANSFORM_ROT_180;
        case 3: return NATIVE_WINDOW_TRANSFORM_ROT_270;
        default: return 0;
    }
}

inline uint8_t* YuvEffect::getNV21ChromaBase(const android_ycbcr& ycbcr) {
    uintptr_t pCB = reinterpret_cast<uintptr_t>(ycbcr.cb);
    uintptr_t pCR = reinterpret_cast<uintptr_t>(ycbcr.cr);
    return reinterpret_cast<uint8_t*>(std::min(pCB, pCR));
}

inline void YuvEffect::clearNV21Planes(const android_ycbcr& ycbcr, int bufWidth, int bufHeight) {
    for (int r = 0; r < bufHeight; ++r) {
        memset(reinterpret_cast<uint8_t*>(ycbcr.y) + r * ycbcr.ystride, Y_PIXEL_BLACK, bufWidth);
    }
    uint8_t* uvBase = getNV21ChromaBase(ycbcr);
    for (int r = 0; r < bufHeight / 2; ++r) {
        memset(uvBase + r * ycbcr.cstride, UV_PIXEL_BLACK, bufWidth);
    }
}

uint64_t YuvEffect::getProducerUsage() {
    enum BufferUsage {
        GPU_RENDER_TARGET = 1 << 9,
        VIDEO_DECODER     = 1 << 22,
    };
    return static_cast<uint64_t>(BufferUsage::VIDEO_DECODER | BufferUsage::GPU_RENDER_TARGET);
}
static bool setUvmUsage(ANativeWindowBuffer *buf, int usage) {
    return am_gralloc_set_uvm_buf_usage(buf->handle, usage);
}


int YuvEffect::prepareWindowBuffer(int dstW, int dstH, WindowBufInfo* outInfo) {
    if (!mWindow.get() || !outInfo) return -EINVAL;
    GraphicBufferMapper &mapper = GraphicBufferMapper::get();
    status_t err = NO_ERROR;

    int frame_width = ((dstW + 31) / 32) * 32;
    int frame_height = dstH;
    if (dstH > dstW && frame_width >= 2176) {
        frame_width = 2160;
    }
    native_window_set_buffers_dimensions(mWindow.get(), frame_width, frame_height);

    ANativeWindowBuffer *buf;
    err = native_window_dequeue_buffer_and_wait(mWindow.get(), &buf);
    if (err != NO_ERROR) {
        return err;
    }
    setUvmUsage(buf, 1);

    Rect bounds(frame_width, frame_height);
    uint64_t usage = getProducerUsage() | GRALLOC_USAGE_SW_READ_NEVER | GRALLOC_USAGE_SW_WRITE_OFTEN;
    if (buf->format != HAL_PIXEL_FORMAT_YCRCB_420_SP) {
        mWindow->queueBuffer(mWindow.get(), buf, -1);
        return -ENOTSUP;
    }

    uint8_t* img = nullptr;
    err = mapper.lock(buf->handle, usage, bounds, (void**)(&img));
    if (err != NO_ERROR || img == nullptr) {
        if (err == NO_ERROR) err = -EINVAL;
        mWindow->queueBuffer(mWindow.get(), buf, -1);
        return err;
    }

    int align_height = am_gralloc_get_aligned_height(buf->handle);
    outInfo->buf = buf;
    outInfo->img = img;
    outInfo->ystride = buf->stride;
    outInfo->cstride = buf->stride;
    outInfo->align_height = align_height;
    outInfo->visibleW = buf->width;
    outInfo->visibleH = buf->height;
    return NO_ERROR;
}

void YuvEffect::clearNV21Window(const WindowBufInfo& info) {
    int yLen = info.visibleH * info.ystride;
    memset(info.img, Y_PIXEL_BLACK, yLen);
    uint8_t* vuBase = info.img + info.ystride * info.align_height;
    for (int r = 0; r < info.visibleH / 2; ++r) {
        memset(vuBase + r * info.cstride, UV_PIXEL_BLACK, info.cstride);
    }
}

void YuvEffect::finishWindowBuffer(const WindowBufInfo& info) {
    GraphicBufferMapper &mapper = GraphicBufferMapper::get();
    mapper.unlock(info.buf->handle);
    mWindow->queueBuffer(mWindow.get(), info.buf, -1);
}

void YuvEffect::copyNV21ToImgAlignedLocal(uint8_t* img,
                                          int stride,
                                          int align_height,
                                          int width,
                                          int height,
                                          const uint8_t* yPlane, size_t yPlaneSize, int yRowStride,
                                          const uint8_t* uPlane, size_t uPlaneSize, int uRowStride, int uPixelStride,
                                          const uint8_t* vPlane, size_t vSize, int vRowStride, int vPixelStride) {
    if (!img || !yPlane || !uPlane || !vPlane || stride <= 0 || width <= 0 || height <= 0) {
        ALOGW("copyNV21ToImgAlignedLocal: invalid params img=%p stride=%d w=%d h=%d", img, stride, width, height);
        return;
    }

    int copyW = width;
    if (stride < copyW) {
        ALOGW("copyNV21ToImgAlignedLocal: clamp width from %d to stride %d", copyW, stride);
        copyW = stride;
    }
    int copyH = height;
    if (align_height > 0 && align_height < copyH) {
        ALOGW("copyNV21ToImgAlignedLocal: clamp height from %d to align_height %d", copyH, align_height);
        copyH = align_height;
    }
    if (yRowStride > 0) {
        int maxHBySrc = (int)(yPlaneSize / (size_t)yRowStride);
        if (maxHBySrc < copyH) {
            ALOGW("copyNV21ToImgAlignedLocal: clamp height by ySize from %d to %d", copyH, maxHBySrc);
            copyH = std::max(0, maxHBySrc);
        }
    }
    for (int r = 0; r < copyH; ++r) {
        size_t srcOff = (size_t)r * (size_t)yRowStride;
        size_t dstOff = (size_t)r * (size_t)stride;
        size_t want = (size_t)copyW;
        if (srcOff + want > yPlaneSize) {
            size_t rem = (yPlaneSize > srcOff) ? (yPlaneSize - srcOff) : 0;
            want = std::min(rem, (size_t)copyW);
        }
        if (want > 0) {
            memcpy(img + dstOff, yPlane + srcOff, want);
        }
    }

    size_t uvOffset = (size_t)stride * (size_t)align_height;
    uint8_t* dstVU = img + uvOffset;

    int halfH_src = height / 2;
    int halfW_src = width / 2;
    int halfH = copyH / 2;
    int halfW = copyW / 2;

    int maxHalfHBySrc = halfH_src;
    if (uRowStride > 0) maxHalfHBySrc = std::min(maxHalfHBySrc, (int)(uPlaneSize / (size_t)uRowStride));
    if (vRowStride > 0) maxHalfHBySrc = std::min(maxHalfHBySrc, (int)(vSize / (size_t)vRowStride));
    int useHalfH = std::min(halfH, std::max(0, maxHalfHBySrc));

    int uPS = (uPixelStride > 0 ? uPixelStride : 1);
    int vPS = (vPixelStride > 0 ? vPixelStride : 1);

    for (int r = 0; r < useHalfH; ++r) {
        size_t dstRowOff = (size_t)r * (size_t)stride;
        uint8_t* outVU = dstVU + dstRowOff;
        for (int c = 0; c < halfW; ++c) {
            size_t vIdx = (size_t)r * (size_t)vRowStride + (size_t)c * (size_t)vPS;
            size_t uIdx = (size_t)r * (size_t)uRowStride + (size_t)c * (size_t)uPS;
            uint8_t v = (vIdx < vSize) ? vPlane[vIdx] : 128;
            uint8_t u = (uIdx < uPlaneSize) ? uPlane[uIdx] : 128;
            size_t outIdx = (size_t)(2 * c);
            if (outIdx + 1 < (size_t)stride) {
                outVU[outIdx + 0] = v;
                outVU[outIdx + 1] = u;
            }
        }
    }
    if (useHalfH != halfH || halfW != (copyW / 2)) {
        ALOGW("copyNV21ToImgAlignedLocal: UV generated with clamp halfH=%d/%d, halfW=%d/%d",
              useHalfH, halfH, halfW, copyW / 2);
    }
}

int YuvEffect::applyWindowTransform(int rotation, float scaleX, float scaleY,
                                    float translateX, float translateY,
                                    int yuvW, int yuvH,
                                    int* outMaxTx, int* outMaxTy) {
    // Set window transform and apply crop; compute translate limits
    if (!mWindow.get()) return -1;

    int transform = rotationToHalTransform(rotation);
    native_window_set_buffers_transform(mWindow.get(), transform);
    native_window_set_scaling_mode(mWindow.get(), NATIVE_WINDOW_SCALING_MODE_SCALE_TO_WINDOW);

    float sx = CLAMP(scaleX, 0.0001f, 1000.0f);
    float sy = CLAMP(scaleY, 0.0001f, 1000.0f);
    bool shrink = (sx < 1.0f) || (sy < 1.0f);

    int cropW = shrink ? yuvW : CLAMP((int)ceil((double)yuvW / sx), 2, yuvW);
    int cropH = shrink ? yuvH : CLAMP((int)ceil((double)yuvH / sy), 2, yuvH);

    int rot = ((rotation / 90) % 4 + 4) % 4;
    int winW = (mOsdW > 0) ? mOsdW : ((mFrameW > 0) ? mFrameW : yuvW);
    int winH = (mOsdH > 0) ? mOsdH : ((mFrameH > 0) ? mFrameH : yuvH);
    int visW = (rot == 1 || rot == 3) ? winH : winW;
    int visH = (rot == 1 || rot == 3) ? winW : winH;

    float targetAspect = (visH > 0) ? (float)visW / (float)visH : 1.0f;
    float cropAspect = (float)cropW / (float)cropH;
    if (cropAspect > targetAspect) {
        cropW = (int)round(cropH * targetAspect);
    } else {
        cropH = (int)round(cropW / targetAspect);
    }

    cropW = CLAMP(((cropW + 1) & ~1), 2, yuvW);
    cropH = CLAMP(((cropH + 1) & ~1), 2, yuvH);
    if (!shrink) {
        if (cropW >= yuvW)  cropW = CLAMP(yuvW - 2, 2, yuvW);
        if (cropH >= yuvH)  cropH = CLAMP(yuvH - 2, 2, yuvH);
        cropW = ((cropW + 1) & ~1);
        cropH = ((cropH + 1) & ~1);
    }

    float baseLeft = (yuvW - cropW) * 0.5f;
    float baseTop  = (yuvH - cropH) * 0.5f;
    if (outMaxTx) *outMaxTx = baseLeft > 0 ? (int)baseLeft : 0;
    if (outMaxTy) *outMaxTy = baseTop  > 0 ? (int)baseTop  : 0;

    int left = (int)round(baseLeft + translateX);
    int top  = (int)round(baseTop + translateY);
    int maxLeft = yuvW - cropW;
    int maxTop  = yuvH - cropH;
    left = CLAMP(left, 0, maxLeft);
    top  = CLAMP(top, 0, maxTop);
    if (left & 1) left = (left == maxLeft) ? (left - 1) : (left + 1);
    if (top  & 1) top  = (top  == maxTop)  ? (top  - 1)  : (top  + 1);

    android_native_rect_t crop = { left, top, left + cropW, top + cropH };
    native_window_set_crop(mWindow.get(), &crop);
    return 0;
}

int YuvEffect::renderDirectFromStored(const YuvEffect::YuvImageData* data) {
    if (!mWindow.get() || !data) {
        return -1;
    }

    int bmpWidth = ((data->width + 1) & ~1);
    int dstW = GRALLOC_ALIGN(bmpWidth, 32);
    int dstH = ((data->height + 1) & ~1);
    WindowBufInfo info;
    int err = prepareWindowBuffer(dstW, dstH, &info);
    if (err != NO_ERROR) {
        return err;
    }

    clearNV21Window(info);

    if (Debug::dumpImage) {
        std::string dumpPath = DUM_DIR_BASE;
        dumpPath += std::to_string(data->width) + "x" + std::to_string(data->height) + "_yuv420.yuv";
        ALOGI("renderDirectFromStored,Debug path: %s",dumpPath.c_str());
        copyNV21ToImgAlignedLocal(
            info.img,
            info.ystride,
            info.visibleH,
            data->width,
            data->height,
            data->yData, data->ySize, data->yStride,
            data->uData, data->uSize, data->uStride, data->uPixelStride,
            data->vData, data->vSize, data->vStride, data->vPixelStride
        );
        mTransformer->saveBmp((const char *) info.img, dumpPath.c_str(), info.visibleH * info.ystride * 3 / 2);
    }

    copyNV21ToImgAlignedLocal(
        info.img,
        info.ystride,
        info.align_height,
        data->width,
        data->height,
        data->yData, data->ySize, data->yStride,
        data->uData, data->uSize, data->uStride, data->uPixelStride,
        data->vData, data->vSize, data->vStride, data->vPixelStride
    );

    finishWindowBuffer(info);
    return NO_ERROR;
}

int YuvEffect::renderWithSoftwareTransform(int rotation, float scaleX, float scaleY,
                                           float translateX, float translateY,
                                           int yuvW, int yuvH,
                                           const uint8_t* yData, size_t ySize, int yStride,
                                           const uint8_t* uData, size_t uSize, int uStride, int uPixelStride,
                                           const uint8_t* vData, size_t vSize, int vStride, int vPixelStride,
                                           int* ioMaxTx, int* ioMaxTy) {
    // Software path: rotate/scale into temporary image and copy into window buffer
    if (!mWindow.get()) {
        return -1;
    }
    native_window_set_buffers_transform(mWindow.get(), 0);

    int winW = (mOsdW > 0) ? mOsdW : ((mFrameW > 0) ? mFrameW : yuvW);
    int winH = (mOsdH > 0) ? mOsdH : ((mFrameH > 0) ? mFrameH : yuvH);
    // Query active size if available; otherwise use window size
    native_window_set_scaling_mode(mWindow.get(), NATIVE_WINDOW_SCALING_MODE_FREEZE);
    native_window_set_crop(mWindow.get(), NULL);

    int rot = ((rotation / 90) % 4 + 4) % 4;
    float sx = CLAMP(scaleX, 0.0001f, 1000.0f);
    float sy = CLAMP(scaleY, 0.0001f, 1000.0f);


    // Build source NV21->I420, crop ROI, rotate, scale, then convert back to NV21
    float imgAspect = (yuvH > 0) ? ((float)yuvW / (float)yuvH) : 1.0f;
    float winAspect = (winH > 0) ? ((float)winW / (float)winH) : 1.0f;
    bool aspectMismatch = std::fabs(imgAspect - winAspect) > 0.0001f;
    bool hasTranslate = (std::fabs(translateX) > 0.0001f) || (std::fabs(translateY) > 0.0001f);
    bool enlarge = (sx > 1.0f) || (sy > 1.0f);
    bool swRotateOnly = ((rot == 1 || rot == 3) && (enlarge || hasTranslate)) ||
                       ((rot == 0 || rot == 2) && aspectMismatch && (enlarge || hasTranslate));
    float sxEff = swRotateOnly ? 1.0f : sx;
    float syEff = swRotateOnly ? 1.0f : sy;
    float txEff = swRotateOnly ? 0.0f : translateX;
    float tyEff = swRotateOnly ? 0.0f : translateY;
    bool shrink = (sxEff < 1.0f) || (syEff < 1.0f);

    if (swRotateOnly) {
        native_window_set_scaling_mode(mWindow.get(), NATIVE_WINDOW_SCALING_MODE_SCALE_TO_WINDOW);
    } else {
        native_window_set_scaling_mode(mWindow.get(), NATIVE_WINDOW_SCALING_MODE_FREEZE);
        native_window_set_crop(mWindow.get(), NULL);
    }

    int cropW = shrink ? yuvW : CLAMP((int)ceil((double)yuvW / sxEff), 1, yuvW);
    int cropH = shrink ? yuvH : CLAMP((int)ceil((double)yuvH / syEff), 1, yuvH);
    cropW = ((cropW + 1) & ~1);
    cropH = ((cropH + 1) & ~1);

    float baseLeft = (yuvW - cropW) * 0.5f;
    float baseTop  = (yuvH - cropH) * 0.5f;
    int left = (int)round(baseLeft + txEff);
    int top  = (int)round(baseTop  + tyEff);

    int maxLeft = yuvW  - cropW;
    int maxTop  = yuvH - cropH;
    left = CLAMP(left, 0, maxLeft);
    top  = CLAMP(top, 0, maxTop);
    if (left & 1) left = (left == maxLeft) ? (left - 1) : (left + 1);
    if (top  & 1) top  = (top  == maxTop)  ? (top  - 1)  : (top  + 1);

    size_t ySizeBytes = (size_t)yuvW * yuvH;
    size_t vuSizeBytes = ySizeBytes / 2;
    std::vector<uint8_t> tmpNV21(ySizeBytes + vuSizeBytes);
    memset(tmpNV21.data(), Y_PIXEL_BLACK, ySizeBytes);
    memset(tmpNV21.data() + ySizeBytes, UV_PIXEL_BLACK, vuSizeBytes);

    copyNV21ToImgAlignedLocal(
        tmpNV21.data(),
        yuvW,
        yuvH,
        yuvW,
        yuvH,
        yData, ySizeBytes, yStride,
        uData, uSize, uStride, uPixelStride,
        vData, vSize, vStride, vPixelStride
    );

    std::vector<uint8_t> srcY(ySizeBytes);
    std::vector<uint8_t> srcU(ySizeBytes / 4);
    std::vector<uint8_t> srcV(ySizeBytes / 4);
    libyuv::NV21ToI420(
        tmpNV21.data(), yuvW,
        tmpNV21.data() + ySizeBytes, yuvW,
        srcY.data(), yuvW,
        srcU.data(), yuvW / 2,
        srcV.data(), yuvW / 2,
        yuvW, yuvH);

    const uint8_t* roiY = srcY.data() + top * yuvW + left;
    const uint8_t* roiU = srcU.data() + (top / 2) * (yuvW / 2) + (left / 2);
    const uint8_t* roiV = srcV.data() + (top / 2) * (yuvW / 2) + (left / 2);
    int roiStrideY = yuvW;
    int roiStrideU = yuvW / 2;
    int roiStrideV = yuvW / 2;

    int visW = (rot == 1 || rot == 3) ? winH : winW;
    int visH = (rot == 1 || rot == 3) ? winW : winH;

    int roiWRot = (rot == 1 || rot == 3) ? cropH : cropW;
    int roiHRot = (rot == 1 || rot == 3) ? cropW : cropH;

    std::vector<uint8_t> rotY((size_t)roiWRot * roiHRot);
    std::vector<uint8_t> rotU((size_t)roiWRot * roiHRot / 4);
    std::vector<uint8_t> rotV((size_t)roiWRot * roiHRot / 4);
    libyuv::RotationMode rmode = libyuv::kRotate0;
    switch (rot) {
        case 1: rmode = libyuv::kRotate90; break;
        case 2: rmode = libyuv::kRotate180; break;
        case 3: rmode = libyuv::kRotate270; break;
        default: rmode = libyuv::kRotate0; break;
    }
    libyuv::I420Rotate(
        roiY, roiStrideY,
        roiU, roiStrideU,
        roiV, roiStrideV,
        rotY.data(), roiWRot,
        rotU.data(), roiWRot / 2,
        rotV.data(), roiWRot / 2,
        cropW, cropH,
        rmode);


    float fitScale;
    float totalScale;
    int limitW;
    int limitH;
    if (rot == 1 || rot == 3) {
        float fitScaleW = (winW > 0 && roiWRot > 0) ? ((float)winW / (float)roiWRot) : 1.0f;
        float fitScaleH = (winH > 0 && roiHRot > 0) ? ((float)winH / (float)roiHRot) : 1.0f;
        float baseScale = std::min(fitScaleW, fitScaleH);
        float extraScale = std::min(sxEff, syEff);
        float unclampedTotal = baseScale * extraScale;
        totalScale = CLAMP(std::min(unclampedTotal, fitScaleW), 0.0001f, 1000.0f);
        fitScale = baseScale;
        limitW = winW;
        limitH = winH;
    } else {
        fitScale = std::min((float)visW / (float)roiWRot, (float)visH / (float)roiHRot);
        float shrinkScale = (shrink ? std::min(sxEff, syEff) : 1.0f);
        totalScale = CLAMP(fitScale * shrinkScale, 0.0001f, 1000.0f);
        limitW = visW;
        limitH = visH;
    }

    int finalW = (int)round(roiWRot * totalScale);
    int finalH = (int)round(roiHRot * totalScale);
    finalW = std::max(2, ((finalW + 1) & ~1));
    finalH = std::max(2, ((finalH + 1) & ~1));

    std::vector<uint8_t> scaledY((size_t)finalW * finalH);
    std::vector<uint8_t> scaledU((size_t)finalW * finalH / 4);
    std::vector<uint8_t> scaledV((size_t)finalW * finalH / 4);
    libyuv::I420Scale(
        rotY.data(), roiWRot,
        rotU.data(), roiWRot / 2,
        rotV.data(), roiWRot / 2,
        roiWRot, roiHRot,
        scaledY.data(), finalW,
        scaledU.data(), finalW / 2,
        scaledV.data(), finalW / 2,
        finalW, finalH,
        libyuv::kFilterBox);

    size_t outYSize = (size_t)finalW * finalH;
    std::vector<uint8_t> outNV21(outYSize + outYSize / 2);
    libyuv::I420ToNV21(
        scaledY.data(), finalW,
        scaledU.data(), finalW / 2,
        scaledV.data(), finalW / 2,
        outNV21.data(), finalW,
        outNV21.data() + outYSize, finalW,
        finalW, finalH);

    int dstW = ((winW + 31) / 32) * 32;
    int dstH = winH;
    if (winH > winW && dstW >= 2176) {
        dstW = 2160;
    }
    WindowBufInfo info;
    int err = prepareWindowBuffer(dstW, dstH, &info);
    if (err != NO_ERROR) {
        return err;
    }
    clearNV21Window(info);

    // Compute copy rectangles (visible vs final), aligned to even values
    int visibleW = info.visibleW;
    int visibleH = info.visibleH;

    int dstOffsetX, dstOffsetY, srcStartX, srcStartY;
    if (finalW <= visibleW) {
        dstOffsetX = ((visibleW - finalW) / 2) & ~1;
        srcStartX  = 0;
    } else {
        dstOffsetX = 0;
        srcStartX  = ((finalW - visibleW) / 2) & ~1;
    }

    if (rot == 1 || rot == 3) {
        if (finalH <= visibleH) {
            dstOffsetY = ((visibleH - finalH) / 2) & ~1;
            srcStartY  = 0;
        } else {
            if (swRotateOnly) {
                // only rotate
                dstOffsetY = 0;
                srcStartY  = ((finalH - visibleH) / 2) & ~1;
            } else {
                int rangeY = finalH - visibleH;
                float signY = (rot == 1) ? -1.0f : +1.0f;

                float normPan = (ioMaxTx && *ioMaxTx > 0)
                                        ? CLAMP(signY * (translateX / (float)(*ioMaxTx)), -1.0f, 1.0f)
                                        : 0.0f;
                srcStartY  = (int)round(((normPan + 1.0f) * 0.5f) * rangeY) & ~1;
                dstOffsetY = 0;

            }
        }
    } else {
        if (finalH <= visibleH) {
            dstOffsetY = ((visibleH - finalH) / 2) & ~1;
            srcStartY  = 0;
        } else {
            dstOffsetY = 0;
            srcStartY  = ((finalH - visibleH) / 2) & ~1;
        }
    }

    int copyW_Y = std::min(visibleW, finalW - srcStartX);
    int copyH_Y = std::min(visibleH, finalH - srcStartY);
    copyW_Y = std::min(copyW_Y, info.ystride - dstOffsetX);
    copyH_Y = std::min(copyH_Y, visibleH - dstOffsetY);


    int copyW_C = std::min(visibleW, finalW - srcStartX);
    int copyH_C = std::min(visibleH / 2, (finalH / 2) - (srcStartY / 2));
    copyW_C = std::min(copyW_C, info.cstride - dstOffsetX);
    copyH_C = std::min(copyH_C, (visibleH / 2) - (dstOffsetY / 2));

    // Copy Y
    const uint8_t* srcYOut = outNV21.data() + srcStartY * finalW + srcStartX;
    for (int y = 0; y < copyH_Y; ++y) {
        memcpy(info.img + (dstOffsetY + y) * info.ystride + dstOffsetX,
               srcYOut + y * finalW,
               copyW_Y);
    }
    const uint8_t* srcVUOut = outNV21.data() + outYSize + (srcStartY / 2) * finalW + srcStartX;

    //for dump
    if (Debug::dumpImage) {
        std::string dumpPath = DUM_DIR_BASE;
        dumpPath += std::to_string(yuvW) + "x" + std::to_string(yuvH) + "_yuv420.yuv";
        ALOGI("renderWithSoftwareTransform,Debug path: %s",dumpPath.c_str());
        uint8_t* vuBase2 = info.img + info.ystride * info.visibleH;
        for (int y = 0; y < copyH_C; ++y) {
            memcpy(vuBase2 + ((dstOffsetY / 2) + y) * info.cstride + dstOffsetX,
                   srcVUOut + y * finalW,
                   copyW_C);
        }
        mTransformer->saveBmp((const char *) info.img, dumpPath.c_str(), info.visibleH * info.ystride * 3 / 2);
    }
    // Copy VU
    for (int y = 0; y < copyH_C; ++y) {
        uint8_t* vuBase = info.img + info.ystride * info.align_height;
        memcpy(vuBase + ((dstOffsetY / 2) + y) * info.cstride + dstOffsetX,
               srcVUOut + y * finalW,
               copyW_C);
    }

    // If rotate-only mode was selected, apply window transform for scale/translate
    if (swRotateOnly) {
        int hwMaxTx = -1, hwMaxTy = -1;
        applyWindowTransform(
            0, sx, sy, translateX, translateY,
            visibleW, visibleH,
            ioMaxTx ? ioMaxTx : &hwMaxTx,
            ioMaxTy ? ioMaxTy : &hwMaxTy
        );
    }

    finishWindowBuffer(info);
    return NO_ERROR;
}

int YuvEffect::processTransform(int rotation, float scaleX, float scaleY,
                                float translateX, float translateY,
                                int yuvW, int yuvH,
                                const YuvImageData* data,
                                int* ioMaxTx, int* ioMaxTy) {
    if (!mWindow.get() || !data) {
        return -1;
    }
    int rot = ((rotation / 90) % 4 + 4) % 4;
    int winW = (mOsdW > 0) ? mOsdW : ((mFrameW > 0) ? mFrameW : yuvW);
    int winH = (mOsdH > 0) ? mOsdH : ((mFrameH > 0) ? mFrameH : yuvH);
    int visW = (rot == 1 || rot == 3) ? winH : winW;
    int visH = (rot == 1 || rot == 3) ? winW : winH;
    float imgAspect = (yuvH > 0) ? ((float)yuvW / (float)yuvH) : 1.0f;
    float winAspect = (visH > 0) ? ((float)visW / (float)visH) : imgAspect;
    bool aspectMismatch = std::fabs(imgAspect - winAspect) > 0.0001f;
    bool shrink = (scaleX < 1.0f) || (scaleY < 1.0f);
    bool forceSoft = ((rot == 1 || rot == 3) && !shrink) || ((rot == 0 || rot == 2) && aspectMismatch && !shrink);
    if (shrink || mSoftTransformMode || forceSoft) {
        return renderWithSoftwareTransform(rotation, scaleX, scaleY, translateX, translateY,
                                          yuvW, yuvH,
                                          data->yData, data->ySize, data->yStride,
                                          data->uData, data->uSize, data->uStride, data->uPixelStride,
                                          data->vData, data->vSize, data->vStride, data->vPixelStride,
                                          ioMaxTx, ioMaxTy);
    }
    applyWindowTransform(rotation, scaleX, scaleY, translateX, translateY, yuvW, yuvH, ioMaxTx, ioMaxTy);
    return renderDirectFromStored(data);
}
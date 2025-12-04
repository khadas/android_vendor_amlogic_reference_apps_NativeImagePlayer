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
#pragma once

#include <utils/RefBase.h>
#include <system/window.h>
#include <hardware/gralloc.h>
#include <libyuv.h>
#include <vector>
#include "YUVTransformer.h"

class YuvEffect : public android::RefBase {
public:
    YuvEffect(android::sp<YUVTransformer> transformer);

    struct YuvImageData {
        uint8_t* yData;
        uint8_t* uData;
        uint8_t* vData;
        int width;
        int height;
        int yStride;
        int uvStride;
        int uStride;
        int vStride;
        int uPixelStride;
        int vPixelStride;
        size_t ySize;
        size_t uSize;
        size_t vSize;
    };

    void setWindow(android::sp<ANativeWindow> win,
                   int osdW, int osdH,
                   int frameW, int frameH);


    int applyWindowTransform(int rotation, float scaleX, float scaleY,
                             float translateX, float translateY,
                             int yuvW, int yuvH,
                             int* outMaxTx, int* outMaxTy);


    int renderWithSoftwareTransform(int rotation, float scaleX, float scaleY,
                                    float translateX, float translateY,
                                    int yuvW, int yuvH,
                                    const uint8_t* yData, size_t ySize, int yStride,
                                    const uint8_t* uData, size_t uSize, int uStride, int uPixelStride,
                                    const uint8_t* vData, size_t vSize, int vStride, int vPixelStride,
                                    int* ioMaxTx, int* ioMaxTy);
    int processTransform(int rotation, float scaleX, float scaleY,
                         float translateX, float translateY,
                         int yuvW, int yuvH,
                         const YuvImageData* data,
                         int* ioMaxTx, int* ioMaxTy);

private:
    android::sp<ANativeWindow> mWindow;
    int mOsdW = 0;
    int mOsdH = 0;
    int mFrameW = 0;
    int mFrameH = 0;

    static inline int rotationToHalTransform(int rotationDegrees);
    static inline uint8_t* getNV21ChromaBase(const android_ycbcr& ycbcr);
    static inline void clearNV21Planes(const android_ycbcr& ycbcr, int bufWidth, int bufHeight);


    static void copyNV21ToImgAlignedLocal(uint8_t* img,
                                          int stride,
                                          int align_height,
                                          int width,
                                          int height,
                                          const uint8_t* yPlane, size_t yPlaneSize, int yRowStride,
                                          const uint8_t* uPlane, size_t uPlaneSize, int uRowStride, int uPixelStride,
                                          const uint8_t* vPlane, size_t vPlaneSize, int vRowStride, int vPixelStride);

    static inline uint64_t getProducerUsage();

    int renderDirectFromStored(const YuvImageData* data);

    android::sp<YUVTransformer> mTransformer;
    bool mSoftTransformMode = false;

    struct WindowBufInfo {
        ANativeWindowBuffer* buf;
        uint8_t* img;
        int ystride;
        int cstride;
        int align_height;
        int visibleW;
        int visibleH;
    };

    int prepareWindowBuffer(int dstW, int dstH, WindowBufInfo* outInfo);
    void clearNV21Window(const WindowBufInfo& info);
    void finishWindowBuffer(const WindowBufInfo& info);

};
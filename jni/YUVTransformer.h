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

#ifndef _YUVTRANSFORMER_H
#define _YUVTRANSFORMER_H
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <atomic>
#include <utils/Mutex.h>
#include <SkColorType.h>
#include <SkImageInfo.h>
#include "ColorTransform.h"

#define GRALLOC_ALIGN(value, base) ((((value) + (base) -1) / (base)) * (base))

class YUVTransformer : public RefBase {
public:
    enum : uint32_t {
        YUV_RANGE_FULL = 1 << 0,
        YUV_RANGE_LIMITED = 1 << 1,
        YUV_COLOR_SPACE_BT610 = 1 << 2,
        YUV_COLOR_SPACE_BT709 = 1 << 3,
        YUV_COLOR_SPACE_BT2020 = 1 << 4,
        YUV_COLOR_SPACE_8_BIT = 1 << 5,
        YUV_COLOR_SPACE_10_BIT = 1 << 6,
        YUV_COLOR_SPACE_12_BIT = 1 << 7,
    };

    YUVTransformer(uint32_t usage);

    void stop() { mStopped = true; };
    void start() { mStopped = false; };
    void rgbToYuv420(uint8_t* rgbBuf, size_t width, size_t height, uint8_t* yPlane,
                     uint8_t* crPlane, uint8_t* cbPlane, size_t chromaStep, size_t yStride,
                     size_t chromaStride, SkColorType colorType);
    void rgbToYuv444(uint8_t* rgbBuf, size_t width, size_t height,uint8_t* outBuf,
                     SkColorType colorType, bool yuvOrder = false);
    void saveBmp(const char *buf, const char* url,int size);

private:
    SkYUVColorSpace getColorSpaceFromUsage(uint32_t usage);
    bool mUseFullRange {false};
    std::atomic_bool mStopped {false};
    android::Mutex mRowLock;
    uint32_t mUsage {YUV_RANGE_LIMITED | YUV_COLOR_SPACE_BT610 | YUV_COLOR_SPACE_8_BIT};
    android::sp<ColorTransform> mColorTransform;
};


#endif //_YUVTRANSFORMER_H

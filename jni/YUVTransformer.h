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

#include <SkColorType.h>
#include <SkImageInfo.h>
#include "ColorTransform.h"

#define GRALLOC_ALIGN(value, base) ((((value) + (base) -1) / (base)) * (base))

class YUVTransformer {
public:
    void rgbToYuv420(uint8_t* rgbBuf, size_t width, size_t height, uint8_t* yPlane,
                     uint8_t* crPlane, uint8_t* cbPlane, size_t chromaStep, size_t yStride, size_t chromaStride, SkColorType colorType);
    void rgbToYuv444(uint8_t* rgbBuf, size_t width, size_t height,uint8_t* outBuf,
                     SkColorType colorType, bool yuvOrder = false);
    void saveBmp(const char *buf, const char* url,int size);
private:
    ColorTransform mTransform_bt601_limited{kRec601_Limited_SkYUVColorSpace};
    ColorTransform mTransform_bt709_limited{kRec709_Limited_SkYUVColorSpace};
    ColorTransform mTransform_bt709_full{kRec709_Full_SkYUVColorSpace};
};


#endif //_YUVTRANSFORMER_H

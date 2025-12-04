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

#ifndef _COLORTRANSFORM_H
#define _COLORTRANSFORM_H

#include <vector>

#include <private/base/SkTPin.h>
#include <effects/SkColorMatrix.h>
#include <utils/RefBase.h>

#define CONVERT(exp) SkTPin(SkScalarRoundToInt(exp), 0, 255)

using RefBase = android::RefBase;

class ColorTransform : public RefBase {
public:
    ColorTransform(SkYUVColorSpace colorSpace, bool rgbToYuv = true) {
        SkColorMatrix colorMatrix = rgbToYuv ? SkColorMatrix::RGBtoYUV(colorSpace) :
                                    SkColorMatrix::YUVtoRGB(colorSpace);

        mMajor.reserve(20);
        colorMatrix.getRowMajor(mMajor.data());
    };

    ColorTransform(const float transform[20]) {
        mMajor.reserve(20);
        std::memcpy(mMajor.data(), transform, 20 * sizeof(float));
    }

    virtual ~ColorTransform() {
        mMajor.clear();
    }

public:
    // ------ RGB to YUV -------
    inline uint8_t y(uint8_t r, uint8_t g, uint8_t b) {
        return CONVERT(mMajor[0] * r + mMajor[1] * g + mMajor[2] * b + mMajor[4] * 255);
    }

    inline uint8_t u(uint8_t r, uint8_t g, uint8_t b) {
        return CONVERT(mMajor[5] * r + mMajor[6] * g + mMajor[7] * b + mMajor[9] * 255);
    }

    inline uint8_t v(uint8_t r, uint8_t g, uint8_t b) {
        return CONVERT(mMajor[10] * r + mMajor[11] * g + mMajor[12] * b + mMajor[14] * 255);
    }

    // ------ YUV to RGB -------
    inline uint8_t r(uint8_t y, uint8_t u, uint8_t v) {
        return CONVERT(mMajor[0] * y + mMajor[1] * u + mMajor[2] * v + mMajor[4] * 255);
    }

    inline uint8_t g(uint8_t y, uint8_t u, uint8_t v) {
        return CONVERT(mMajor[5] * y + mMajor[6] * u + mMajor[7] * v + mMajor[9] * 255);
    }

    inline uint8_t b(uint8_t y, uint8_t u, uint8_t v) {
        return CONVERT(mMajor[10] * y + mMajor[11] * u + mMajor[12] * v + mMajor[14] * 255);
    }

private:
    std::vector<float> mMajor;
};

#endif //_COLORTRANSFORM_H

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

#include "YUVTransformer.h"

#include <fcntl.h>

#include <utils/Log.h>
#include <effects/SkColorMatrix.h>

#include <libyuv.h>
#include "Debug.h"

SkYUVColorSpace YUVTransformer::getColorSpaceFromUsage(uint32_t usage) {
    if (usage & YUV_COLOR_SPACE_BT610) {
        if ((usage & YUV_COLOR_SPACE_8_BIT) == 0) {
            ALOGE("Rec601 only supports 8bit, ignore bit size");
        }

        if (usage & YUV_RANGE_LIMITED) {
            return kRec601_Limited_SkYUVColorSpace;
        }
        ALOGE("Rec601 only supports Limited range");
        return kIdentity_SkYUVColorSpace;
    }

    if (usage & YUV_COLOR_SPACE_BT709) {
        if ((usage & YUV_COLOR_SPACE_8_BIT) == 0) {
            ALOGE("Rec709 only supports 8bit, ignore bit size");
        }

        if (usage & YUV_RANGE_LIMITED) {
            return kRec709_Limited_SkYUVColorSpace;
        } else if (usage & YUV_RANGE_FULL) {
            return kRec709_Full_SkYUVColorSpace;
        }

        ALOGE("No available range for bt709 8bit");
        return kIdentity_SkYUVColorSpace;
    }

    if (usage & YUV_COLOR_SPACE_BT2020) {
        if (usage & YUV_COLOR_SPACE_8_BIT) {
            if (usage & YUV_RANGE_LIMITED) {
                return kBT2020_8bit_Limited_SkYUVColorSpace;
            } else if (usage & YUV_RANGE_FULL) {
                return kBT2020_8bit_Full_SkYUVColorSpace;
            }

            ALOGE("No available range for bt2020 8bit");
            return kIdentity_SkYUVColorSpace;
        } else if (usage & YUV_COLOR_SPACE_10_BIT) {
            if (usage & YUV_RANGE_LIMITED) {
                return kBT2020_10bit_Limited_SkYUVColorSpace;
            } else if (usage & YUV_RANGE_FULL) {
                return kBT2020_10bit_Full_SkYUVColorSpace;
            }

            ALOGE("No available range for bt2020 10bit");
            return kIdentity_SkYUVColorSpace;
        } else if (usage & YUV_COLOR_SPACE_12_BIT) {
            if (usage & YUV_RANGE_LIMITED) {
                return kBT2020_12bit_Limited_SkYUVColorSpace;
            } else if (usage & YUV_RANGE_FULL) {
                return kBT2020_12bit_Full_SkYUVColorSpace;
            }

            ALOGE("No available range for bt2020 12bit");
            return kIdentity_SkYUVColorSpace;
        } else {
            ALOGE("BT2020 only supports 8/10/12bit");
        }
    }

    ALOGE("Unsupported YUV standard, return default 601 limited");
    return kIdentity_SkYUVColorSpace;
}

YUVTransformer::YUVTransformer(uint32_t usage) {
    mUsage = usage;
    mUseFullRange = mUsage & YUV_RANGE_FULL;
    SkYUVColorSpace colorSpace = getColorSpaceFromUsage(mUsage);

    if (colorSpace == kIdentity_SkYUVColorSpace) {
        ALOGE("YUVTransformer, Can not found color space for usage: %#x", usage);
        return;
    }
    ALOGD("YUVTransformer, using color space: %d", colorSpace);
    mColorTransform = new ColorTransform(colorSpace);
}

/**
 * Convert from RGB 888 to Y'CbCr using the conversion specified in JFIF v1.02
 */
void YUVTransformer::rgbToYuv420(uint8_t* rgbBuf, size_t width, size_t height, uint8_t* yPlane,
                                uint8_t* crPlane, uint8_t* cbPlane, size_t chromaStep,
                                size_t yStride, size_t chromaStride, SkColorType colorType) {
    uint8_t R, G, B;
    size_t index = 0;

    if (!mUseFullRange && Debug::useLibYUV &&
        colorType != kAlpha_8_SkColorType && colorType != kGray_8_SkColorType) {
        int w = static_cast<int>(width);
        int h = static_cast<int>(height);
        int src_stride = w * 4; // assume 4 bytes per pixel; adjusted by API selection
        const uint8_t* src = reinterpret_cast<const uint8_t*>(rgbBuf);
        int ret = 0;
        switch (colorType) {
            case kBGRA_8888_SkColorType:
                // BGRA in Skia maps to ARGB in libyuv on little-endian
                ALOGE("rgbToYuv420 kBGRA_8888_SkColorType--libyuv");
                ret = libyuv::ARGBToNV21(src, src_stride,
                                         yPlane, static_cast<int>(yStride),
                                         crPlane, static_cast<int>(chromaStride),
                                         w, h);
                break;
            case kRGBA_8888_SkColorType:
                ALOGE("rgbToYuv420 RGBA_8888_SkColorType--libyuv");
                // RGBA maps to ABGR in libyuv on little-endian
                ret = libyuv::ABGRToNV21(src, src_stride,
                                         yPlane, static_cast<int>(yStride),
                                         crPlane, static_cast<int>(chromaStride),
                                         w, h);
                break;
            default:
                // Fallback assume ARGB layout
                ALOGE("rgbToYuv420 default case--libyuv");
                ret = libyuv::ARGBToNV21(src, src_stride,
                                         yPlane, static_cast<int>(yStride),
                                         crPlane, static_cast<int>(chromaStride),
                                         w, h);
                break;
        }
        if (ret == 0) return; // success, skip fallback
        // otherwise fall through to original implementation
    }

    ALOGI_IF(mUseFullRange && Debug::useLibYUV, "Using custom transform for full range YUV420.");

    for (size_t j = 0; j < height; j++) {
        uint8_t* cr = crPlane;
        uint8_t* cb = cbPlane;
        uint8_t* y = yPlane;
        bool jEven = (j & 1) == 0;
        android::AutoMutex _lock(mRowLock);
        for (size_t i = 0; i < width; i++) {
            if (mStopped) {
                mStopped = false;
                return;
            }
            if (colorType == kAlpha_8_SkColorType || colorType == kGray_8_SkColorType) {
                uint8_t gray = rgbBuf[index++];
                R = gray;
                G = gray;
                B = gray;
            } else {
                R = rgbBuf[index++];
                G = rgbBuf[index++];
                B = rgbBuf[index++];
                // Skip alpha
                index++;
            }

            *y++ = mColorTransform->y(R, G, B);
            if (jEven && (i & 1) == 0) {
                *cb = mColorTransform->u(R, G, B);
                *cr = mColorTransform->v(R, G, B);
                cr += chromaStep;
                cb += chromaStep;
            }
        }
        yPlane += yStride;
        if (jEven) {
            crPlane += chromaStride;
            cbPlane += chromaStride;
        }
    }
}

void  YUVTransformer::rgbToYuv444(uint8_t* rgbBuf, size_t width, size_t height,uint8_t* outBuf,
        SkColorType colorType, bool yuvOrder){
    uint8_t R, G, B;
    size_t index = 0;
    size_t outindex = 0;

    if (!mUseFullRange && Debug::useLibYUV &&
        colorType != kAlpha_8_SkColorType && colorType != kGray_8_SkColorType) {
        int w = static_cast<int>(width);
        int h = static_cast<int>(height);
        const uint8_t* src = reinterpret_cast<const uint8_t*>(rgbBuf);
        const uint8_t* src_argb = nullptr;
        uint8_t* tmp_argb = nullptr;

        if (colorType == kBGRA_8888_SkColorType) {
            // BGRA byte order matches libyuv ARGB (B,G,R,A) on little-endian
            src_argb = src;
        } else if (colorType == kRGBA_8888_SkColorType) {
            // Use libyuv to accelerate RGBA→ARGB byte swizzle
            tmp_argb = (uint8_t*)malloc(width * height * 4);
            if (tmp_argb) {
                for (int j = 0; j < h; ++j) {
                    const uint8_t* src_row = src + j * w * 4;
                    uint8_t* dst_row = tmp_argb + j * w * 4;
                    for (int i = 0; i < w; ++i) {
                        const uint8_t R = src_row[i * 4 + 0];
                        const uint8_t G = src_row[i * 4 + 1];
                        const uint8_t B = src_row[i * 4 + 2];
                        const uint8_t A = src_row[i * 4 + 3];
                        dst_row[i * 4 + 0] = B; // ARGB layout
                        dst_row[i * 4 + 1] = G;
                        dst_row[i * 4 + 2] = R;
                        dst_row[i * 4 + 3] = A;
                    }
                }
                src_argb = tmp_argb;
            }
        } else {
            // Fallback assume ARGB layout
            src_argb = src;
        }
        if (src_argb) {
            uint8_t* y = (uint8_t*)malloc(w * h);
            uint8_t* u = (uint8_t*)malloc(w * h);
            uint8_t* v = (uint8_t*)malloc(w * h);
            if (y && u && v) {
                ALOGE("rgbToYuv444 default case--libyuv");
                int ret = libyuv::ARGBToI444(src_argb, w * 4, y, w, u, w, v, w, w, h);
                if (ret == 0) {
                    // Row packing: write valid width then pad tail to strideAligned
                    size_t strideAligned = GRALLOC_ALIGN(width, 32);
                    for (size_t j = 0; j < height; ++j) {
                        const uint8_t* y_row = y + j * w;
                        const uint8_t* u_row = u + j * w;
                        const uint8_t* v_row = v + j * w;
                        uint8_t* out_row = outBuf + j * strideAligned * 3;
                        // Write interleaved 444 for 'width' pixels
                        if (yuvOrder) {
                            for (size_t i = 0; i < width; ++i) {
                                out_row[i * 3 + 0] = y_row[i];
                                out_row[i * 3 + 1] = u_row[i];
                                out_row[i * 3 + 2] = v_row[i];
                            }
                        } else {
                            for (size_t i = 0; i < width; ++i) {
                                out_row[i * 3 + 0] = v_row[i];
                                out_row[i * 3 + 1] = u_row[i];
                                out_row[i * 3 + 2] = y_row[i];
                            }
                        }
                        // Pad end of row to strideAligned
                        size_t tail = (strideAligned - width) * 3;
                        if (tail) {
                            memset(out_row + width * 3, 0, tail);
                        }
                    }
                    // Success: free temps and return, skip manual path
                    if (tmp_argb) free(tmp_argb);
                    free(y); free(u); free(v);
                    return;
                }
            }
            // On failure, fall back to manual implementation
            if (tmp_argb) free(tmp_argb);
            if (y) free(y);
            if (u) free(u);
            if (v) free(v);
        }
    }

    ALOGI_IF(mUseFullRange && Debug::useLibYUV, "Using custom transform for full range YUV444.");

    size_t stride = GRALLOC_ALIGN(width, 32);
    for (size_t j = 0; j < height; j++) {
        android::AutoMutex _lock(mRowLock);
        for (size_t i = 0; i < stride; i++) {
            if (mStopped) {
                mStopped = false;
                return;
            }
            if (i<width) {
                if (colorType == kAlpha_8_SkColorType) {
                    uint8_t gray = rgbBuf[index++];
                    R = gray;
                    G = gray;
                    B = gray;
                }else {
                    R = rgbBuf[index++];
                    G = rgbBuf[index++];
                    B = rgbBuf[index++];
                    // Skip alpha
                    index++;
                }
            }else {
                R = 0;
                G = 0;
                B = 0;
            }

            if (yuvOrder) {
                outBuf[outindex++] = mColorTransform->y(R, G, B);
                outBuf[outindex++] = mColorTransform->u(R, G, B);
                outBuf[outindex++] = mColorTransform->v(R, G, B);
            } else {
                //need change to vuy according to vpp module
                outBuf[outindex++] = mColorTransform->v(R, G, B);
                outBuf[outindex++] = mColorTransform->u(R, G, B);
                outBuf[outindex++] = mColorTransform->y(R, G, B);
            }
        }
    }
}

void YUVTransformer::saveBmp(const char *buf, const char* url,int size) {
    int fd = -1;
    int write_num = 0;

    fd = open(url,O_RDWR | O_CREAT,0660);
    if (fd < 0) {
        ALOGE("write file:%s open error\n",url);
        return;
    }

    write_num = write(fd, buf, size);
    if (write_num <= 0) {
        ALOGE("write file write_num=%d error\n",write_num);
    }
    close(fd);
}

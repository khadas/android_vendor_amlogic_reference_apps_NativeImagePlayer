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
#include "ImagePlayer.h"
#include "NinePatchPeeker.h"
#include <hwui/ImageDecoder.h>
#include <fcntl.h>
#include <math.h>
#include <sys/stat.h>
#include "TIFF2RGBA.h"

#define LOG_NDEBUG 0
#define LOG_TAG "SurfaceOverlay-jni_tif"
#define SURFACE_4K_WIDTH 3840
#define SURFACE_4K_HEIGHT 2160
static jclass    gDecodeException_class;
static jmethodID gDecodeException_constructorMethodID;
static jfieldID bmphandler;
static jlong TIF_STREAM_ID = 1;
// These need to stay in sync with ImageDecoder.java's Error constants.
enum Error {
    kSourceException     = 1,
    kSourceIncomplete    = 2,
    kSourceMalformedData = 3,
};


// Clear and return any pending exception for handling other than throwing directly.
static jthrowable get_and_clear_exception(JNIEnv* env) {
    jthrowable jexception = env->ExceptionOccurred();
    if (jexception) {
        env->ExceptionClear();
    }
    return jexception;
}
   void clearBmp(SkBitmap* bmp) {
           if (bmp != NULL) {
               if (!bmp->isNull()) {
                   bmp->reset();
                   delete bmp;
               }
           }
    }
    static SkColorType colorTypeForScaledOutput(SkColorType colorType) {
        switch (colorType) {
            case kUnknown_SkColorType:
            case kGray_8_SkColorType:
            case kAlpha_8_SkColorType:
            case kRGBA_F16_SkColorType:
                return kN32_SkColorType;
            default:
                break;
        }

        return colorType;
    }


    bool decodeInnerTif(JNIEnv *env, jobject obj1, jstring filePath, jint maxWidth, jint maxHeight){

        ScopedUtfChars path(env, filePath);
        const char* path_c_str = path.c_str();
        int imageWidth = 0;
        int imageHeight = 0;
        int targetWidth = 0;
        int targetHeight = 0;
        TIFF2RGBA *mTif;
        mTif = new TIFF2RGBA();
        mTif->tiffDecodeBound(path_c_str, &imageWidth, &imageHeight);
        if ((imageWidth > MAX_PIC_SIZE) || (imageHeight > MAX_PIC_SIZE)) {
            ALOGE("decode tiff size is too large, we only support w < %d and h < %d, now image size w:%d, h:%d",
                  MAX_PIC_SIZE, MAX_PIC_SIZE, imageWidth, imageHeight);
            delete mTif;
            mTif = NULL;
            return false;
        }
        SkBitmap *bitmap = new SkBitmap();
        int ret = mTif->tiffDecoder(path_c_str, bitmap);
        imageWidth = bitmap->width();
        imageHeight = bitmap->height();
        ALOGI("decode tiff result:%d, width:%d, height:%d", ret, imageWidth,
                  imageHeight);


        jclass bmpinfo_class = FindClassOrDie(env,"com/droidlogic/imageplayer/decoder/TifInfo");
        jfieldID bmpW = GetFieldIDOrDie(env, bmpinfo_class,"mBmpWidth","I");
        jfieldID bmpH = GetFieldIDOrDie(env, bmpinfo_class,"mBmpHeight","I");

        env->SetIntField(obj1, bmpW, imageWidth);
        env->SetIntField(obj1, bmpH,imageHeight);

        if (imageHeight <= 0 && imageWidth <= 0) {
             clearBmp(bitmap);
             return false;
        }

        //compute samplesize
        targetWidth = imageWidth;
        targetHeight = imageHeight;
        if (imageWidth > maxWidth || imageHeight > maxHeight) {
            float scaleVal = 1.0f*imageWidth/maxWidth  > 1.0f*imageHeight/maxHeight ?
                  1.0f*imageWidth/imageWidth : 1.0f*imageHeight/maxHeight;
            int sampleSize = round(scaleVal);
            if (sampleSize > 1) {
                targetWidth = (int)(imageWidth/sampleSize);
                targetHeight = (int)(imageHeight/sampleSize);
            }
        }

        jclass bmpinfo = FindClassOrDie(env,"com/droidlogic/imageplayer/decoder/TifInfo");
        bmphandler = GetFieldIDOrDie(env,bmpinfo,"mNativeBmpPtr","J");
        //if (targetWidth != imageWidth && targetHeight != imageHeight) {
            ALOGD("cover height and width %dx%d->%dx%d",imageWidth,imageHeight,targetWidth,targetHeight);
            SkBitmap devBitmap;
            SkColorType colorType = colorTypeForScaledOutput(bitmap->colorType());
            SkImageInfo devinfo = SkImageInfo::Make(targetWidth, targetHeight,
                       colorType, bitmap->alphaType());

            devBitmap.setInfo(devinfo);
            sk_sp<VBitmap> devNativeBitmap = VBitmap::allocateAshmemBitmap(&devBitmap);
            SkRect srcRect = SkRect::MakeLTRB(0,0,imageWidth, imageHeight);
            SkRect destRect = SkRect::MakeLTRB(0,0,targetWidth, targetHeight);
            SkCanvas *canvas =  new SkCanvas(devBitmap);
            SkPaint paint;
            paint.setAntiAlias(true);
            paint.setDither(true);

            canvas->save();
            bool filter = false;
            //canvas->drawBitmap(*bitmap, srcRect, destRect, &paint);
            canvas->drawImageRect(bitmap->asImage(), srcRect, destRect,
                SkSamplingOptions(filter ? SkFilterMode::kLinear : SkFilterMode::kNearest),
                &paint, SkCanvas::kFast_SrcRectConstraint);
            canvas->restore();
            delete canvas;
            devNativeBitmap->setImmutable();
            env->SetLongField(obj1,bmphandler,reinterpret_cast<jlong>(devNativeBitmap.release()));
            clearBmp(bitmap);
            bitmap = NULL;
        //}
        //clear mTif
        if (NULL != mTif) {
            delete mTif;
            mTif = NULL;
        }
        return true;
   }


void nativeReleaseTif(JNIEnv *env, jobject obj1,jlong nativePtr){
    long bmp = env->GetLongField(obj1,bmphandler);
    ALOGE("nativeRelease %ld",bmp);
    if (bmp != 0) {
        env->SetLongField(obj1,bmphandler,0);
        auto ptr= reinterpret_cast<VBitmap*>(bmp);
        SkSafeUnref(ptr);
    }
}

static const JNINativeMethod gMethod[] = {
    {"decodeInnerTif",               "(Ljava/lang/String;II)Z",             (void*)decodeInnerTif },
    {"nativeReleaseTif",           "(J)V",               (void*)nativeReleaseTif},
    };

int register_com_droidlogic_imageplayer_decoder_TifInfo(JNIEnv* env) {
    gDecodeException_class = MakeGlobalRefOrDie(env, FindClassOrDie(env, "android/graphics/ImageDecoder$DecodeException"));
    gDecodeException_constructorMethodID = GetMethodIDOrDie(env, gDecodeException_class, "<init>", "(ILjava/lang/String;Ljava/lang/Throwable;Landroid/graphics/ImageDecoder$Source;)V");
    return android::RegisterMethodsOrDie(env, "com/droidlogic/imageplayer/decoder/TifInfo", gMethod,
                                         NELEM(gMethod));
}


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

package com.droidlogic.imageplayer.decoder;

import android.graphics.Bitmap;
import android.util.Log;


public class MediaCodecBmpInfo extends BmpInfo {
    private static final String TAG = "MediaCodecBmpInfo";

    private MediaCodecImageDecoder mMediaCodecDecoder;
    public Bitmap mDecodedBitmap;
    private boolean mUseMediaCodec = false;
    private boolean mUseYuvDirect = false;
    private String mFilePath;
    private long mYuvDataPtr = 0;

    @Override
    public boolean setDataSource(String filePath) {
        this.filePath = filePath;
        mFilePath = filePath;

        Log.d(TAG, "setDataSource: " + filePath);


        try {

            if (MediaCodecImageDecoder.isMediaCodecSupported() &&
                MediaCodecImageDecoder.isJpegFile(filePath)) {

                Log.d(TAG, "Attempting MediaCodec decode for JPEG: " + filePath);

                mMediaCodecDecoder = new MediaCodecImageDecoder();


                int maxWidth = 0;
                int maxHeight = 0;
                if (mImagePlayer != null) {
                    maxWidth = mImagePlayer.getMxW();
                    maxHeight = mImagePlayer.getMxH();
                }


                mUseYuvDirect = shouldUseYuvDirect();


                //check whether bindsurface, need disconnect first, or else will report config error
                if (ImagePlayer.getProperties(MediaCodecImageDecoder.PROP_DIRECT_SURFACE_OUTPUT, true) && mImagePlayer.bindSurface) {
                     Log.d(TAG, "unbind surface");
                     mImagePlayer.unbindSurface();
                }
                mDecodedBitmap = mMediaCodecDecoder.decodeJpeg(filePath, maxWidth, maxHeight, mUseYuvDirect, mImagePlayer.getSurfaceView());

                if (mDecodedBitmap != null) {
                    Log.d(TAG, "MediaCodec decode successful: " +
                          mDecodedBitmap.getWidth() + "x" + mDecodedBitmap.getHeight() +
                          ", useYuvDirect=" + mUseYuvDirect);


                    mBmpWidth = mDecodedBitmap.getWidth();
                    mBmpHeight = mDecodedBitmap.getHeight();
                    mSampleSize = 1.0f;
                    mUseMediaCodec = true;
                    mCurrentStatus = Status.SETDATASOURCE;


                    if (mUseYuvDirect) { // Not implemented here; not used
                        mYuvDataPtr = mMediaCodecDecoder.getYuvDataPointer();
                        Log.d(TAG, "YUV data pointer: 0x" + Long.toHexString(mYuvDataPtr));
                    }

                    return true;
                } else {
                    Log.w(TAG, "MediaCodec decode failed, falling back to native decoder");
                    cleanupMediaCodec();
                }
            } else {
                Log.d(TAG, "MediaCodec not supported or not a JPEG file, using native decoder");
            }
        } catch (Exception e) {
            Log.w(TAG, "MediaCodec processing exception, falling back to native decoder: " +
                  e.getClass().getSimpleName() + " - " + e.getMessage(), e);
            cleanupMediaCodec();
        }

        mUseMediaCodec = false;
        return super.setDataSource(filePath);
    }



    @Override
    public boolean decode() {
        if (mUseMediaCodec && mDecodedBitmap != null) {
            Log.d(TAG, "Using MediaCodec decoded bitmap, skipping native decode");


            mCurrentStatus = Status.DECODE;
            return true;
        } else {

            Log.d(TAG, "Using native decode");
            return super.decode();
        }
    }

    public boolean isUseMediaCodec() {
        return mUseMediaCodec;
    }


    @Override
    public boolean renderFrame(int fit, int rotation) {
        if (mUseMediaCodec && mDecodedBitmap != null) {
            Log.d(TAG, "Rendering MediaCodec decoded frame, useYuvDirect=" + mUseYuvDirect);

            if (mCurrentStatus == Status.DECODE) {
                if (mUseYuvDirect && mYuvDataPtr != 0) {

                    return renderYuvFrame(fit, rotation);
                }

            }

            return false;
        } else {

            Log.d(TAG, "Using native render");
            return super.renderFrame(fit, rotation);
        }
    }

    @Override
    public void release() {
        Log.d(TAG, "Releasing MediaCodecBmpInfo");
        cleanupMediaCodec();
        super.release();
    }


    private boolean shouldUseYuvDirect() {

        boolean yuvDirectEnabled =  ImagePlayer.getProperties("debug.imageplayer.yuv_direct", true);

        Log.d(TAG, "YUV direct mode enabled: " + yuvDirectEnabled);
        return yuvDirectEnabled;
    }


    private boolean renderYuvFrame(int fit, int rotation) {
        if (mYuvDataPtr == 0) {
            Log.e(TAG, "YUV data pointer is null");
            return false;
        }

        Log.d(TAG, "Rendering YUV frame directly, fit=" + fit + ", rotation=" + rotation);

        try {

            boolean ret = nativeShowYuv(mYuvDataPtr, mBmpWidth, mBmpHeight, fit, rotation);

            if (ret) {
                mRendered = true;
                mCurrentStatus = Status.PLAYING;
                Log.d(TAG, "YUV frame rendered successfully");
            } else {
                Log.e(TAG, "Failed to render YUV frame");
            }

            return ret;
        } catch (Exception e) {
            Log.e(TAG, "Exception in YUV rendering", e);
            return false;
        }
    }


    private void cleanupMediaCodec() {

        if (mYuvDataPtr != 0) {
            releaseYuvDataFromNative(mYuvDataPtr);
            mYuvDataPtr = 0;
        }

        if (mMediaCodecDecoder != null) {
            mMediaCodecDecoder.release();
            mMediaCodecDecoder = null;
        }

        if (mDecodedBitmap != null && !mDecodedBitmap.isRecycled()) {
            mDecodedBitmap.recycle();
            mDecodedBitmap = null;
        }

        mUseMediaCodec = false;
        mUseYuvDirect = false;
    }



    private native boolean nativeShowYuv(long yuvDataPtr, int width, int height, int fit, int rotation);



    private native void releaseYuvDataFromNative(long yuvDataPtr);


    public boolean isUsingMediaCodec() {
        return mUseMediaCodec;
    }


    public boolean isUsingYuvDirect() {
        return mUseYuvDirect;
    }


    public long getYuvDataPointer() {
        return mYuvDataPtr;
    }


    public Bitmap getMediaCodecBitmap() {
        return mDecodedBitmap;
    }

    @Override
    public String toString() {
        return "MediaCodecBmpInfo{" +
                "filePath='" + mFilePath + '\'' +
                ", usingMediaCodec=" + mUseMediaCodec +
                ", bitmapSize=" + (mDecodedBitmap != null ?
                    mDecodedBitmap.getWidth() + "x" + mDecodedBitmap.getHeight() : "null") +
                ", status=" + mCurrentStatus +
                '}';
    }
}

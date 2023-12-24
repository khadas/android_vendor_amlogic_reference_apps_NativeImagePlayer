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


import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;

import android.system.ErrnoException;
import android.util.Log;

public class TifInfo  extends BmpInfo {

    private String TAG = "TifInfo";

    @Override
    public boolean setDataSource(String filePath) {
        this.filePath = filePath;
        File file = new File(filePath);
        if (!file.canRead()) {
            Log.d("TAG", "cannot read");
            return false;
        }
        this.mCurrentStatus = Status.SETDATASOURCE;
        return true;
    }

    @Override
    public boolean decode() {
            int maxWidth = mImagePlayer.getMxW();
            int maxHeight = mImagePlayer.getMxH();
            Log.d(TAG, "maxWidth:" + maxWidth + ",mmaxHeight:" + maxHeight);

            boolean ret =  decodeInnerTif(filePath, maxWidth, maxHeight);
            this.mCurrentStatus = Status.DECODE;
            return ret;
    }

    @Override
    public boolean renderFrame(int fit, int rotation) {
        boolean ret = false;
        if (mCurrentStatus == Status.DECODE) {
            ret = ( 0 == mImagePlayer.nativeShow(mNativeBmpPtr, fit, rotation, false));
            this.mCurrentStatus = Status.PLAYING;
        }
        return ret;
    }
    @Override
    public void release() {
        if (mCurrentStatus == Status.DECODE || mCurrentStatus == Status.PLAYING)
            nativeReleaseTif(mNativeBmpPtr);
        mBmpWidth = 0;
        mBmpHeight = 0;
        mSampleSize = 1;
        this.mCurrentStatus = Status.STOP;
    }

    private native boolean decodeInnerTif(String file, int maxWidth, int maxHeight);

    private native void nativeReleaseTif(long bmp);

    @Override
    public String toString() {
        return "TifInfo{" +
                "mBmpWidth=" + mBmpWidth +
                ", mBmpHeight=" + mBmpHeight +
                ", mSampleSize=" + mSampleSize +
                ", filePath='" + filePath + '\'' +
                ", mNativeBmpPtr=" + mNativeBmpPtr +
                '}';
    }
}

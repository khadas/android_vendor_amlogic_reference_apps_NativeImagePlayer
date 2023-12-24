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

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.IOException;

import com.droidlogic.app.SystemControlManager;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import android.provider.Settings;

public class ImagePlayer {
    public static final String TAG = "ImagePlayer";
    private static final String AXIS = "/sys/class/video/device_resolution";
    private static ImagePlayer mImagePlayerInstance;

    public static final int FIT_DEFAULT = -1;
    public static final int FIT_ORIGINAL = -2;

    //0: osd, 1: auto, 2: video
    private static final String PROP_VIEW_MODE = "debug.imageplayer.view_mode";
    private static final String PROP_SHOW_IMG_INFO = "debug.imageplayer.show_img_info";
    private static final String PROP_OSD_LIMITED_SIZE = "debug.imageplayer.osd_limited_size";
    public static final String PROP_VIDEO_IMAGE_FORMAT_YUV444 = "debug.imageplayer.video_fmt_444";
    private final int mOsdMaxImagePixels;

    private int mShowingFit = -1;
    private int mViewMode;
    private final boolean mShowImageInfo;
    private final boolean mVideoImageUsingYuv444;
    private boolean mIsShowToOsd = true;
    private Size mOsdLimitedSize = null;
    private String mDebugImageInfo = "";
    private Bitmap mBitmap;

    /**
     * Always playing image to OSD
     */
    public static final int VIEW_MODE_FAST_OSD = 0;
    /**
     * Select the appropriate display target, default mode
     */
    public static final int VIEW_MODE_AUTO_HD = 1;
    /**
     * Always playing image to Video Composer
     */
    public static final int VIEW_MODE_VC_UHD = 2;

    private EmbeddedView mEmbeddedView;
    private OsdImageView mOsdImageView;
    private NetImageLoader mNetImageLoader;

    static {
        System.loadLibrary("image_jni");
    }

    Object lockObject = new Object();
    BmpInfo mBmpInfoHandler;
    BmpInfo mLastBmpInfo;
    public boolean bindSurface;
    private int mScreenHeight;
    private int mScreenWidth;
    private PrepareReadyListener mReadyListener;
    private HandlerThread mWorkThread;
    private WorkHandler mWorkHandler;
    private Handler mUiHandler = new Handler(Looper.getMainLooper());
    private Status mStatus = Status.IDLE;
    private String mImageFilePath;
    private SurfaceView mSurfaceView;
    private final int mOsdWidth = getProperties("ro.surface_flinger.max_graphics_width", 3840);
    private final int mOsdHeight = getProperties("ro.surface_flinger.max_graphics_height", 2160);
    private Context mContext;
    private int mCurrentSurfaceWidth;
    private int mCurrentSurfaceHeight;

    private static class RequestParams {
        float scaleX;
        float scaleY;
        int translateX;
        int translateY;
        int rotateDegree;
        Rect crop;
        boolean redraw;

        public Runnable getFinishCallback() {
            return finishCallback;
        }

        public void setFinishCallback(Runnable finishCallback) {
            this.finishCallback = finishCallback;
        }

        Runnable finishCallback;

        public Rect getCrop() {
            return crop;
        }

        public void setCrop(Rect crop) {
            this.crop = crop;
        }

        public float getScaleX() {
            return scaleX;
        }

        public void setScaleX(float scaleX) {
            this.scaleX = scaleX;
        }

        public float getScaleY() {
            return scaleY;
        }

        public void setScaleY(float scaleY) {
            this.scaleY = scaleY;
        }

        public int getTranslateX() {
            return translateX;
        }

        public void setTranslateX(int translateX) {
            this.translateX = translateX;
        }

        public int getTranslateY() {
            return translateY;
        }

        public void setTranslateY(int translateY) {
            this.translateY = translateY;
        }

        public float getRotateDegree() {
            return rotateDegree;
        }

        public void setRotateDegree(int rotateDegree) {
            this.rotateDegree = rotateDegree;
        }

        public boolean isRedraw() {
            return redraw;
        }

        public void setRedraw(boolean redraw) {
            this.redraw = redraw;
        }

        @Override
        public String toString() {
            return "RequestParams{" +
                    "scaleX=" + scaleX +
                    ", scaleY=" + scaleY +
                    ", translateX=" + translateX +
                    ", translateY=" + translateY +
                    ", rotateDegree=" + rotateDegree +
                    ", redraw=" + redraw +
                    ", finishCallback=" + finishCallback +
                    '}';
        }
    }

    private final class WorkHandler extends Handler {
        public static final int WHAT_SET_DATA_SOURCE_CHECKED = 0;
        public static final int WHAT_SET_DATA_SOURCE = 1;
        public static final int WHAT_DECODE = 2;
        public static final int WHAT_SHOW_FRAME = 3;
        public static final int WHAT_PREPARE_DELAYED = 4;
        public static final int WHAT_SCALE = 5;
        public static final int WHAT_ROTATE = 6;
        public static final int WHAT_TRANSLATE = 7;
        public static final int WHAT_ROTATE_SCALE = 8;
        public static final int WHAT_RESTORE = 9;
        public static final int WHAT_RELEASE = 10;
        public static final int WHAT_CROP_SCALE = 11;

        String whatToString(int what) {
            switch (what) {
                case WHAT_SET_DATA_SOURCE_CHECKED:
                    return "WHAT_SET_DATA_SOURCE_CHECKED";
                case WHAT_SET_DATA_SOURCE:
                    return "WHAT_SET_DATA_SOURCE";
                case WHAT_DECODE:
                    return "WHAT_DECODE";
                case WHAT_SHOW_FRAME:
                    return "WHAT_SHOW_FRAME";
                case WHAT_PREPARE_DELAYED:
                    return "WHAT_PREPARE_DELAYED";
                case WHAT_SCALE:
                    return "WHAT_SCALE";
                case WHAT_ROTATE:
                    return "WHAT_ROTATE";
                case WHAT_TRANSLATE:
                    return "WHAT_TRANSLATE";
                case WHAT_ROTATE_SCALE:
                    return "WHAT_ROTATE_SCALE";
                case WHAT_RESTORE:
                    return "WHAT_RESTORE";
               case WHAT_RELEASE:
                    return "WHAT_RELEASE";
               case WHAT_CROP_SCALE:
                    return "WHAT_CROP_SCALE";
            }

            return "Error request!!";
        }

        public WorkHandler(Looper looper) {
            super(looper);
        }

        @Override
        public void handleMessage(Message msg) {
            RequestParams requestParams = (RequestParams) msg.obj;
            Runnable callback = requestParams.getFinishCallback();

            Log.i(TAG, "handleMessage, what: " + whatToString(msg.what) + ", requestParams: " + requestParams);

            switch (msg.what) {
                case WHAT_SET_DATA_SOURCE_CHECKED:
                    handleSetDataSourceChecked();
                    break;
                case WHAT_SET_DATA_SOURCE:
                    handleSetDataSource();
                    break;
                case WHAT_DECODE:
                    handleDecode();
                    break;
                case WHAT_PREPARE_DELAYED:
                    handlePrepareDelayed();
                    break;
                case WHAT_SHOW_FRAME:
                    handleShowFrame();
                    break;
                case WHAT_ROTATE_SCALE:
                    nativeRotateScaleCrop(requestParams.rotateDegree, requestParams.scaleX,
                            requestParams.scaleY, requestParams.redraw);
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_SCALE:
                    nativeScale(requestParams.scaleX, requestParams.scaleY,
                            requestParams.redraw);
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_ROTATE:
                    nativeRotate(requestParams.rotateDegree, requestParams.redraw);
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_TRANSLATE:
                    nativeTranslate(requestParams.translateX, requestParams.translateY,
                            requestParams.redraw);
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_CROP_SCALE:
                    Rect crop = requestParams.getCrop();
                    if (crop == null) {
                        Log.e(TAG, "In WHAT_CROP_SCALE, crop is invalid: " + crop);
                        return;
                    }

                    Log.d(TAG, "Input crop: " + crop + ", mCurrentSurfaceWidth= " +
                            mCurrentSurfaceWidth + ", mCurrentSurfaceHeight= " + mCurrentSurfaceHeight
                            + ", mScreenWidth= " + mScreenWidth + ", mScreenHeight= " + mScreenHeight);
                    if (!crop.isEmpty() && (mCurrentSurfaceWidth != mScreenWidth ||
                            mCurrentSurfaceHeight != mScreenHeight)) {
                        float scalX = mCurrentSurfaceWidth / (float) mScreenWidth;
                        float scalY = mCurrentSurfaceHeight / (float) mScreenHeight;
                        crop.set(Math.round(crop.left * scalX), Math.round(crop.top * scalY),
                                Math.round(crop.right * scalX), Math.round(crop.bottom * scalY));
                    }
                    Log.d(TAG, "Scaled crop: " + crop);

                    nativeSetCropScale(crop.left, crop.top, crop.right, crop.bottom, requestParams.redraw);
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_RESTORE:
                    nativeRestore();
                    if (callback != null) {
                        callback.run();
                    }
                    break;
                case WHAT_RELEASE:
                    if (mBmpInfoHandler != null) {
                        Log.d(TAG, "releasework" + mBmpInfoHandler);
                        mBmpInfoHandler.release();
                        mBmpInfoHandler = null;
                        mStatus = Status.IDLE;
                    }
                    nativeRelease();
                    break;
            }

            super.handleMessage(msg);
        }
    }

    private void handleShowFrame() {
        if (bindSurface) {
            Log.d(TAG, "mStatus= " + mStatus + ", mShowingFit= " + mShowingFit);
            if (mStatus != Status.PREPARED && mStatus != Status.PLAYING) {
                return;
            }

            if (mBmpInfoHandler == null) {
                Log.e(TAG, "ShowFrame, mBmpInfoHandler is null.");
                if (mReadyListener != null) {
                    mReadyListener.playerr(mImageFilePath);
                }
                return;
            }

            boolean rendered = mBmpInfoHandler.mRendered;
            int rotation = getJpgExifOrientationRotate(mImageFilePath);
            int rotateScreen = Settings.System.getInt(mContext.getContentResolver(), Settings.System.USER_ROTATION, 0);
            Log.d(TAG, "user rotate screen:" + rotateScreen);
            if (rotateScreen == 1) {
                Log.d(TAG, "update window size");
                updateWindowSize(mScreenHeight, mScreenWidth);
            }
            int needport = getProperties("debug.image.port", 0);
            if (needport == 1) {
                updateWindowSize(mScreenHeight, mScreenWidth);
            }

            Log.d(TAG, "mBmpInfo: " + mBmpInfoHandler + "**" + mBmpInfoHandler.mNativeBmpPtr
                    + "  mStatus: " + mStatus + ", rendered: " + rendered);
            if ((mBmpInfoHandler instanceof GifBmpInfo) &&
                    ((GifBmpInfo) mBmpInfoHandler).mFrameCount > 0) {
                Log.d(TAG, "((GifBmpInfo)mBmpInfoHandler).mFrameCount" + ((GifBmpInfo) mBmpInfoHandler).mFrameCount);
                long startMs = SystemClock.uptimeMillis();

                if (mBmpInfoHandler.renderFrame(mShowingFit, 0)) {
                    mStatus = Status.PLAYING;
                    Log.d(TAG, "GifRender cost: " + (SystemClock.uptimeMillis() - startMs) + "ms");

                    long decodeStartMs = SystemClock.uptimeMillis();
                    mBmpInfoHandler.decodeNext();
                    Log.d(TAG, "GifDecode cost: " + (SystemClock.uptimeMillis() - decodeStartMs) + "ms");
                    int duration = ((GifBmpInfo) mBmpInfoHandler).getDuration();

                    long decodeElapseTime = SystemClock.uptimeMillis() - startMs;
                    long delayMs = duration - decodeElapseTime;
                    if (delayMs < 0) delayMs = 0;

                    Log.d(TAG, "((GifBmpInfo)mBmpInfoHandler).getDuration: " + duration + ", delayMs= " + delayMs);
                    sendRequest(WorkHandler.WHAT_SHOW_FRAME, requestParams1 -> {
                    }, 200);
                    if (!rendered && mReadyListener != null) {
                        mReadyListener.played(mBmpInfoHandler.filePath);
                    }
                }
            } else if ((mBmpInfoHandler.mNativeBmpPtr != 0) /*&& mBmpInfoHandler.renderFrame(mShowingFit)*/) {
                Log.d(TAG, "ShowFrame run: start  mBmpInfoHandler.mNativeBmpPtr");

                boolean ret = mBmpInfoHandler.renderFrame(mShowingFit, rotation);
                if (ret) {
                    mStatus = Status.PLAYING;
                    mShowingFit = -1;
                    mUiHandler.post(() -> updateViewVisibility());
                    if (!rendered && mReadyListener != null && mBmpInfoHandler != null) {
                        Log.d(TAG, "ShowFrame run played start");
                        mReadyListener.played(mBmpInfoHandler.filePath);

                        Log.d(TAG, "ShowFrame run played end");
                    }
                    Log.d(TAG, "ShowFrame ok");
                } else {
                    Log.e(TAG, "show frame fail");
                    if (!rendered && mReadyListener != null) {
                        Log.e(TAG, "cannot display");
                        mReadyListener.playerr(mBmpInfoHandler.filePath);

                    }
                }
            }  else if ((mBmpInfoHandler instanceof MediaCodecBmpInfo) && ((MediaCodecBmpInfo)mBmpInfoHandler).getYuvDataPointer() != 0 ) {
                Log.d(TAG, "showFrame mediaCodec yuv mode");
                boolean ret = mBmpInfoHandler.renderFrame(mShowingFit, rotation);
                if (ret) {
                    mStatus = Status.PLAYING;
                    mShowingFit = -1;
                    mUiHandler.post(()->updateViewVisibility());
                    if (!rendered && mReadyListener != null && mBmpInfoHandler != null) {
                        Log.d(TAG, "ShowFrame run played start");
                        mReadyListener.played(mBmpInfoHandler.filePath);

                        Log.d(TAG, "ShowFrame run played end");
                    }
                    Log.d(TAG, "ShowFrame ok");
                } else {
                    Log.e(TAG, "show frame fail");
                    if (!rendered && mReadyListener != null ) {
                        Log.e(TAG, "cannot display");
                        mReadyListener.playerr(mBmpInfoHandler.filePath);

                    }
                }
            } else {
                Log.d(TAG, "go here");
            }
        } else if (getProperties(MediaCodecImageDecoder.PROP_DIRECT_SURFACE_OUTPUT, true)) {
            Log.d(TAG, "has direct to surfaceView, no need show");
            mStatus = Status.PLAYING;
            if (mReadyListener != null && mBmpInfoHandler != null) {
                Log.d(TAG, "ShowFrame run played start");
                mReadyListener.played(mBmpInfoHandler.filePath);

                Log.d(TAG, "ShowFrame run played end");
            }
            Log.d(TAG, "ShowFrame ok");
        } else {
            Log.d(TAG,"here--3");
            sendRequest(WorkHandler.WHAT_SHOW_FRAME, requestParams1 -> {
            }, 200);
        }
    }

    private void handlePrepareDelayed() {
        boolean ready = (mReadyListener != null);
        if (ready) {
            mStatus = Status.PREPARED;

            mReadyListener.Prepared((mBmpInfoHandler != null) ?
                    mBmpInfoHandler.filePath : null);
        } else {
            sendRequest(WorkHandler.WHAT_PREPARE_DELAYED, requestParams1 -> {
            }, 200);
        }
    }

    private void handleDecode() {
        if (mBmpInfoHandler == null) {
            if (mReadyListener != null) {
                mReadyListener.playerr(mImageFilePath);
            }
            return;
        }
        Log.d(TAG, "decodeRunnable");
        boolean decodeOk = mBmpInfoHandler.decode();
        boolean ready = (mReadyListener != null);
        Log.d(TAG, "decodeOk: " + decodeOk + " ready: " + ready);
        if (decodeOk && ready) {
            mStatus = Status.PREPARED;
            if (mBmpInfoHandler == null) {
                Log.d(TAG, "maybe release");
                return;
            }
            Log.d(TAG, "mBmpInfoHandler.filePath:" + mBmpInfoHandler.filePath);
            mReadyListener.Prepared(mBmpInfoHandler.filePath);
        } else if (decodeOk) {
            sendRequest(WorkHandler.WHAT_PREPARE_DELAYED, requestParams1 -> {
            }, 200);
        } else {
            if (mReadyListener != null) {
                mReadyListener.playerr(mBmpInfoHandler.filePath);
            }
            Log.d(TAG, "cannot display");
        }
    }

    private void handleSetDataSource() {
        boolean ret = true;
        synchronized (lockObject) {
            Log.d(TAG, "setDataSourceWork enter");
            mBmpInfoHandler = BmpInfoFactory.getBmpInfo(mImageFilePath);
            if (mBmpInfoHandler == null) {
                Log.e(TAG, "setDataSourceWork, mBmpInfoHandler is null");
                if (mReadyListener != null) {
                    mReadyListener.playerr(mImageFilePath);
                }
                return;
            }

            mBmpInfoHandler.setImagePlayer(ImagePlayer.this);
            ret = mBmpInfoHandler.setDataSource(mImageFilePath);
            Log.d(TAG, "setDataSource" + mImageFilePath + "@" +
                    mBmpInfoHandler + "----" + ret);
            if (mBmpInfoHandler == null) {
                Log.d(TAG, "maybe release, do nothing,return");
                return;
            }
            if (!ret && mBmpInfoHandler instanceof GifBmpInfo) {
                if (mLastBmpInfo != null) {
                    mLastBmpInfo.release();
                }
                mBmpInfoHandler = BmpInfoFactory.getStaticBmpInfo();
                mBmpInfoHandler.setImagePlayer(ImagePlayer.this);
                ret = mBmpInfoHandler.setDataSource(mImageFilePath);
                mLastBmpInfo = mBmpInfoHandler;
            }
        }
        if (ret) {
            Log.d(TAG, "mStatus:" + mStatus);
            int imageW = mBmpInfoHandler.getBmpWidth();
            int imageH = mBmpInfoHandler.getBmpHeight();
            if (mCurrentSurfaceWidth == 3840 && mCurrentSurfaceHeight == 2160
                    && imageW <= 1920 && imageH <= 1080) {
                Log.d(TAG, "image is small, update surface size to surfaceview size");
                int w, h;
                if (mSurfaceView != null) {
                    w = mSurfaceView.getWidth();
                    h = mSurfaceView.getHeight();
                } else {
                    w = 1920;
                    h = 1080;
                }
                Log.d(TAG, "update window size, w:" + w + ",h:" + h);
                updateWindowSize(w, h);
                mCurrentSurfaceWidth = w;
                mCurrentSurfaceHeight = h;
            } else if (mCurrentSurfaceHeight < mScreenHeight && mCurrentSurfaceWidth < mScreenWidth
                    && imageH >= mScreenHeight && imageW >= mScreenWidth) {
                Log.d(TAG, "large image, update window size to screen size");
                updateWindowSize(mScreenWidth, mScreenHeight);
                mCurrentSurfaceWidth = mScreenWidth;
                mCurrentSurfaceHeight = mScreenHeight;
            }

            sendRequest(WorkHandler.WHAT_DECODE, requestParams1 -> {
            });
        }
        Log.d(TAG, "setDataSourceWork end");
    }

    private void handleSetDataSourceChecked() {
        Log.d(TAG, "setDataSourceCheckedWork enter");
        mIsShowToOsd = isDisplayToOsd(mImageFilePath);
        if (mBitmap != null && mIsShowToOsd) {
            Log.d(TAG, "has bitmap");
            //Drawable drawable = new BitmapDrawable(mBitmap);
            mUiHandler.post(() -> setDataSourceInternal(mImageFilePath, null));
        } else {
            mUiHandler.post(() -> setDataSourceInternal(mImageFilePath, null));
        }

        Log.d(TAG, "setDataSourceCheckedWork end");
    }

    public boolean CurrentBmpAvailable() {
        if (mIsShowToOsd && mOsdImageView != null) {
            return true;
        }

        if (mBmpInfoHandler != null) {
            if ((mBmpInfoHandler instanceof GifBmpInfo) &&
                    ((GifBmpInfo) mBmpInfoHandler).mFrameCount > 0) {
                return true;
            }
            if (!(mBmpInfoHandler instanceof GifBmpInfo) && mBmpInfoHandler.mNativeBmpPtr != 0) {
                return true;
            }
            if ((mBmpInfoHandler instanceof MediaCodecBmpInfo) && ((MediaCodecBmpInfo)mBmpInfoHandler).mDecodedBitmap != null) {
                return true;
            }
        }
        return false;
    }

    private int getJpgExifOrientationRotate(String filePath) {
        String mime = BmpInfoFactory.getMimeType(filePath);
        if (mime.contains("image/jpeg")) {
            ExifInterface exif = null;
            try {
                exif = new ExifInterface(filePath);
                int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED);

                switch (orientation) {
                    case ExifInterface.ORIENTATION_ROTATE_90:

                        Log.d(TAG, "90 --rotate");
                        return 90;
                    case ExifInterface.ORIENTATION_ROTATE_180:

                        Log.d(TAG, "180 --rotate");
                        return 180;
                    case ExifInterface.ORIENTATION_ROTATE_270:

                        Log.d(TAG, "270 --rotate");
                        return 270;

                    default:
                        break;
                }
            } catch (IOException e) {
                Log.d(TAG, "getJpgExifOrientationRotate error");
                e.printStackTrace();
            }
        }
        return 0;
    }

    private ImagePlayer() {
        mViewMode = getProperties(PROP_VIEW_MODE, VIEW_MODE_VC_UHD);
        mShowImageInfo = getProperties(PROP_SHOW_IMG_INFO, false);
        mVideoImageUsingYuv444 = getProperties(PROP_VIDEO_IMAGE_FORMAT_YUV444, false);
        mOsdMaxImagePixels = getPanelFrameSize();
        mNetImageLoader = new NetImageLoader();

        try {
            mOsdLimitedSize = Size.parseSize(getProperties(PROP_OSD_LIMITED_SIZE, "1920x1080"));
        } catch (NumberFormatException e) {
            Log.e(TAG, PROP_OSD_LIMITED_SIZE + " format error, using default 1920x1080");
            mOsdLimitedSize = Size.parseSize("1920x1080");
        }
        Log.d(TAG, "ImagePlayer create");
    }

    public synchronized static ImagePlayer getInstance() {
        if (mImagePlayerInstance == null) {
            mImagePlayerInstance = new ImagePlayer();
        }
        return mImagePlayerInstance;
    }

    private void appendDebugInfo(String infoSegment, boolean post) {
        if (mShowImageInfo) {
            if (post) {
                mDebugImageInfo = mDebugImageInfo.concat(infoSegment);
            } else { // pre-concat
                mDebugImageInfo = infoSegment.concat(mDebugImageInfo);
            }
        }
    }

    public void setPrepareListener(PrepareReadyListener listener) {
        this.mReadyListener = listener;
        Log.d(TAG, "setPrepared, mReadyListener = " + listener);

    }

    public int[] getTranslateLimits() {
        try {
            int[] limits = nativeGetTranslateLimits();
            Log.d(TAG, "getTranslateLimits: " + (limits == null ? "null" : ("[" + limits[0] + "," + limits[1] + "]")));
            return limits;
        } catch (Throwable t) {
            Log.w(TAG, "getTranslateLimits JNI failed", t);
            return null;
        }
    }

    public int[] getCurrentTranslate() {
        try {
            int[] current = nativeGetCurrentTranslate();
            Log.d(TAG, "getCurrentTranslate: " + (current == null ? "null" : ("[" + current[0] + "," + current[1] + "]")));
            return current;
        } catch (Throwable t) {
            Log.w(TAG, "getCurrentTranslate JNI failed", t);
            return null;
        }
    }

    public PrepareReadyListener getPrepareListener() {
        return this.mReadyListener;
    }

    public boolean setDataSource(String filePath) {
        mImageFilePath = filePath;

        if (mSurfaceView == null || mOsdImageView == null) {
            RetryUtil.retryIf(TAG + "_setDataSource", mUiHandler,
                    () -> setDataSourceChecked(mImageFilePath),
                    () -> (mSurfaceView == null || mOsdImageView == null));
        } else {
            setDataSourceChecked(mImageFilePath);
        }
        return true;
    }

    private void setDataSourceChecked(String path) {
        mDebugImageInfo = "";

        boolean netImage = NetImageLoader.isNetImage(path);
        if (mEmbeddedView != null) {
            mEmbeddedView.showNetImageStateWindow(netImage);
        }

        if (netImage) {
            loadImageFromInternet(path);
        } else {
            sendRequest(WorkHandler.WHAT_SET_DATA_SOURCE_CHECKED, requestParams -> {
            });
        }
    }

    private void loadImageFromInternet(String path) {
        mNetImageLoader.start();
        mNetImageLoader.load(path, (phase, drawable, info) -> {
            if (phase == NetImageLoader.LoadPhase.SUCCESS) {
                if (info.isAnimated) {
                    mIsShowToOsd = true;
                } else if (drawable instanceof BitmapDrawable) {
                    Bitmap bitmap = ((BitmapDrawable) drawable).getBitmap();
                    if (bitmap != null) {
                        //TODO: isDisplayToOsd(bitmap); considering show large image to video
                        mIsShowToOsd = isDisplayToOsd(bitmap); // Just for fill debug info
                        mIsShowToOsd = true;
                    } else {
                        mIsShowToOsd = true;
                    }
                }

                if (mReadyListener != null) {
                    mReadyListener.netImageLoaded(path);
                }

                setDataSourceInternal(path, drawable);
            } else {
                Log.e(TAG, phase.toString());

                if (phase == NetImageLoader.LoadPhase.FAILED) {
                    if (mReadyListener != null) {
                        mReadyListener.netImageLoaded(path);
                        mReadyListener.playerr(path);
                    }
                } else {
                    if (mReadyListener != null) {
                        mReadyListener.netImageLoading(path);
                    }
                }
            }
            if (mEmbeddedView == null) {
                Log.d(TAG, "mEmbeddedView is null, return");
                return;
            }
            // Update Downloading state
            switch (phase) {
                case SUCCESS:
                    mEmbeddedView.showNetImageStateWindow(false);
                    break;
                case FAILED:
                    mEmbeddedView.setNetImageState(phase.name() + "\n" + phase.phaseDescription);
                    break;
                case DOWNLOADING:
                    mEmbeddedView.setNetImageState(phase.name() + ":" + phase.phaseDescription);
                    break;
                default:
                    mEmbeddedView.setNetImageState(phase.name());
                    break;
            }
        });
    }


    private void setDataSourceInternal(String path, Drawable drawable) {
        Log.d(TAG, "setDataSourceInternal: " + path + ", mIsShowToOsd: " + mIsShowToOsd);

        {
            appendDebugInfo(mIsShowToOsd ? "Target: OSD\n" : "Target: Video(" +
                    (mVideoImageUsingYuv444 ? "yuv444" : "yuv420") + ")\n", false);
            appendDebugInfo(path.substring(path.lastIndexOf("/") + 1) + "\n\n", false);
        }

        if (mIsShowToOsd) {
            boolean ok = (drawable != null) ? mOsdImageView.setDrawable(drawable)
                    : mOsdImageView.setImagePath(path);
            if (ok) {
                mStatus = Status.PREPARED;
                if (mReadyListener != null) {
                    mReadyListener.Prepared(path);
                }
            } else {
                // Transferring to native if osd can not handle playing
                mIsShowToOsd = false;
                sendRequest(WorkHandler.WHAT_SET_DATA_SOURCE, null);
            }
        } else {
            sendRequest(WorkHandler.WHAT_SET_DATA_SOURCE, null);
        }
    }

    private void updateViewVisibility() {
        Log.d(TAG, "updateViewVisibility, mIsShowToOsd: " + mIsShowToOsd);
        if (mEmbeddedView != null) {
            mEmbeddedView.flipView(mIsShowToOsd);
            mEmbeddedView.setInfo(mDebugImageInfo);
        }
    }

    /**
     * set display target mode, OSD only, auto, video only
     *
     * @param viewMode :VIEW_MODE_FAST_OSD, VIEW_MODE_AUTO_HD, VIEW_MODE_VC_UHD
     */
    public void setViewMode(int viewMode) {
        mViewMode = viewMode;
    }

    public static int getPanelFrameSize() {
        final int defaultSize = 100 * 1024 * 1024; // 100 MB;
        return Math.max(getProperties("ro.hwui.max_texture_allocation_size", defaultSize),
                defaultSize);
    }

    private boolean isDisplayToOsd(String filePath) {
        // Only for gif display to OSD now
        //return filePath.toLowerCase().endsWith(".gif");

        // Always play gif to osd
        mBitmap = null;
        if (filePath.toLowerCase().endsWith(".gif")) {
            return true;
        }

        if (filePath.toLowerCase().endsWith(".tif") || filePath.toLowerCase().endsWith(".tiff") ) {//android can't deal this type image, so use not osd
            return false;
        }

        if (mViewMode == VIEW_MODE_VC_UHD) {
            return false;
        } else {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            mBitmap = BitmapFactory.decodeFile(filePath);
            if (mBitmap == null) {
                appendDebugInfo("Bad Image" + "\n", true);
                Log.e(TAG, "Decode image: " + filePath + " failed");
                return false;
            }

            return isDisplayToOsd(mBitmap);
        }
    }

    private boolean isDisplayToOsd(Bitmap bitmap) {
        /* Limiting max image size for displaying to osd */
        int osdLimitedWidth = mOsdLimitedSize.getWidth();
        int osdLimitedHeight = mOsdLimitedSize.getHeight();

        { // Debug scope
            String viewMode = null;
            switch (mViewMode) {
                case VIEW_MODE_FAST_OSD:
                    viewMode = "Osd only";
                    break;
                case VIEW_MODE_VC_UHD:
                    viewMode = "Video only";
                    break;
                case VIEW_MODE_AUTO_HD:
                    viewMode = "Auto";
                    break;
                default:
                    viewMode = "Unknown";
                    break;
            }
            appendDebugInfo("ViewMode: " + viewMode + "\n", true);
            appendDebugInfo("Image size: " + bitmap.getWidth() + "x" + bitmap.getHeight() + "\n", true);
            appendDebugInfo("OSD size: " + mSurfaceView.getWidth() + " x " + mSurfaceView.getHeight() + "\n", true);
            appendDebugInfo("OSD limited size: " + osdLimitedWidth + " x " + osdLimitedHeight + "\n", true);
            appendDebugInfo("Video size: " + mScreenWidth + " x " + mScreenHeight, true);
        }
        Log.d(TAG, "view mode:" + mViewMode);

        if (mViewMode == VIEW_MODE_FAST_OSD) {
            if (bitmap.getByteCount() > mOsdMaxImagePixels) {
                Log.e(TAG, "Bitmap is too big, can not be drawn on OSD, show on video");
                return false;
            }

            return true;
        } else if (mViewMode == VIEW_MODE_VC_UHD) {
            return false;
        } else if (mViewMode == VIEW_MODE_AUTO_HD) {
            if (bitmap.getByteCount() > mOsdMaxImagePixels) {
                Log.e(TAG, "Bitmap is too big, can not be drawn on OSD, show on video");
                return false;
            }

            int osdWidth = mSurfaceView != null ? mSurfaceView.getWidth() : mOsdWidth;
            int osdHeight = mSurfaceView != null ? mSurfaceView.getHeight() : mOsdHeight;
            int videoWidth = mScreenWidth;
            int videoHeight = mScreenHeight;

            Log.d(TAG, "osdSize: [" + osdWidth + "x" + osdHeight + "]," +
                    "imageSize: [" + bitmap.getWidth() + "x" + bitmap.getHeight() + "]," +
                    "videoSize: [" + videoWidth + "x" + videoHeight + "], bitmap.getByteCount: " + bitmap.getByteCount());

            // Max osd allowed limited to 1920x1080
            int limitedOsdW = Math.min(osdWidth, osdLimitedWidth);
            int limitedOsdH = Math.min(osdHeight, osdLimitedHeight);

            Log.d(TAG, "limitedOsdW: " + limitedOsdW + ", limitedOsdH: " + limitedOsdH);

            /*if (videoWidth <= limitedOsdW || videoHeight <= limitedOsdH) {//if image too large may anr
                // No need show to video
                return true;
            }*/

            return bitmap.getWidth() <= limitedOsdW && bitmap.getHeight() <= limitedOsdH;
        }

        // OSD first
        return true;
    }

    public void bindSurface(final SurfaceHolder holder) {
        int surfaceWidth = 0;
        int surfaceHeight = 0;
        if (mScreenWidth > 0 && mScreenHeight > 0) {
            surfaceWidth = mScreenWidth;
            surfaceHeight = mScreenHeight;
        } else {
            surfaceWidth = mSurfaceView.getWidth();
            surfaceHeight = mSurfaceView.getHeight();
            Log.w(TAG, "bindSurface, Can not recognized screen size, using view size");
        }

        if (mBmpInfoHandler != null ) {
            int imageW = mBmpInfoHandler.getBmpWidth();
            int imageH = mBmpInfoHandler.getBmpHeight();
            if (surfaceWidth == 3840 && surfaceHeight ==2160 && imageW <= 1920 && imageH <= 1080 ) {
                surfaceWidth = mSurfaceView.getWidth();
                surfaceHeight = mSurfaceView.getHeight();
            }
        }

        final int fSurfaceWidth = surfaceWidth;
        final int fSurfaceHeight = surfaceHeight;
        mWorkHandler.post(() -> {
            Log.i(TAG, "bindSurface, Screen size: [" + fSurfaceWidth + " x " + fSurfaceHeight +
                    "], usingYuv444: " + mVideoImageUsingYuv444);
            bindSurface(holder.getSurface(), fSurfaceWidth, fSurfaceHeight, mVideoImageUsingYuv444);
            mCurrentSurfaceWidth = fSurfaceWidth;
            mCurrentSurfaceHeight = fSurfaceHeight;
            bindSurface = true;
        });

    }

    public boolean show() {
        return show(FIT_DEFAULT);
    }


    /**
     * @param fit Using {@link Matrix.ScaleToFit#ordinal()}.
     *            {@link ImagePlayer#FIT_DEFAULT} for default action.
     *            {@link ImagePlayer#FIT_ORIGINAL} will show as origin picture base on left-top.
     *            Otherwise will be treat as FitCenter.
     * @return
     */
    public boolean show(int fit) {
        Log.d(TAG, "show" + mStatus + " " + mSurfaceView);
        if (mStatus != Status.PREPARED && mStatus != Status.PLAYING) {
            return false;
        }

        mShowingFit = fit;

        if (mIsShowToOsd) {
            RetryUtil.retryIf(TAG + "_show_osd", mUiHandler, () -> {
                if (fit == FIT_DEFAULT || fit == FIT_ORIGINAL) {
                    mOsdImageView.setExtendsScaleType(fit);
                } else {
                    mOsdImageView.setFit(OsdImageView.intToScaleFit(fit));
                }

                mOsdImageView.show();
                mStatus = Status.PLAYING;
                updateViewVisibility();
                if (mReadyListener != null) {
                    mReadyListener.played(mImageFilePath);
                }
            }, () -> {
                Log.d(TAG, "mOsdImageView: " + mOsdImageView + ", mOsdImageView.isReady: " + mOsdImageView.isReady());
                return (mOsdImageView == null || !mOsdImageView.isReady());
            });
        } else {
            RetryUtil.retryIf(TAG + "_show", mUiHandler, () -> {
                if ((mBmpInfoHandler instanceof MediaCodecBmpInfo) && (((MediaCodecBmpInfo)mBmpInfoHandler).getYuvDataPointer() != 0 || !((MediaCodecBmpInfo)mBmpInfoHandler).isUseMediaCodec())) {
                    Log.d(TAG, "jpeg----bindsurface");
                    if (!bindSurface) {
                        bindSurface(mSurfaceView.getHolder());
                    }
                }
                if (!(mBmpInfoHandler instanceof MediaCodecBmpInfo)) {
                    Log.d(TAG, "not jpeg---bindsurface");
                    if (!bindSurface) {
                        bindSurface(mSurfaceView.getHolder());
                    }
                }
                sendRequest(WorkHandler.WHAT_SHOW_FRAME, requestParams -> {
                });
            }, () -> (mSurfaceView == null || mSurfaceView.getSurfaceControl() == null));
        }

        return true;
    }

    private Point viewSizeToAxisSize(int width, int height) {
        int targetWidth;
        int targetHeight;

        int viewWidth = mOsdWidth;
        int viewHeight = mOsdHeight;
        int screenWidth = mScreenWidth;
        int screenHeight = mScreenHeight;

        int rot = getProperties("persist.sys.builtinrotation", 0);
        if (rot == 1 || rot == 3) {
            int tmp = viewWidth;
            viewWidth = viewHeight;
            viewHeight = tmp;

            tmp = screenWidth;
            screenWidth = screenHeight;
            screenHeight = tmp;
        }

        Log.d(TAG, "viewSizeToAxisSize, width= " + width + ", height= " + height +
                ", viewWidth= " + viewWidth + ", viewHeight= " + viewHeight +
                ", mScreenWidth= " + screenWidth + ", mScreenHeight= " + screenHeight);

        if (viewWidth == screenWidth && viewHeight == screenHeight) {
            targetWidth = width;
            targetHeight = height;
        } else {
            targetWidth = (int) ((float) width / viewWidth * screenWidth);
            targetHeight = (int) ((float) height / viewHeight * screenHeight);
        }

        return new Point(targetWidth, targetHeight);
    }

    public boolean updateWindowDimension(int width, int height) {
        Log.d(TAG, "updateWindowSize: " + width + " x " + height);

        if (width <= 0 || height <= 0) {
            Log.w(TAG, "No need update for invalid or not changed");
            return false;
        }

        RetryUtil.retryIf(TAG + "_updateWindowDimension", mUiHandler,
                () -> {
                    if (mIsShowToOsd) {
                        mEmbeddedView.relayout(width, height);
                    } else {
                        final Point point = viewSizeToAxisSize(width, height);
                        mWorkHandler.post(() -> updateWindowSize(point.x, point.y));
                    }

                    if (mStatus == Status.PLAYING && mImageFilePath != null) {
                        Log.d(TAG, "Replay in updateWindowDimension");
                        setDataSourceChecked(mImageFilePath);
                        show(mShowingFit);
                    }
                },
                () -> (mSurfaceView == null || mOsdImageView == null));

        return true;
    }

    public void setDisplay(SurfaceView surfaceview) {
        Log.d(TAG, "setDisplay");
        if (mEmbeddedView != null) {
            mEmbeddedView.release();
        }

        mEmbeddedView = new EmbeddedView(surfaceview.getContext());
        mEmbeddedView.mountTo(surfaceview, () -> {
            mOsdImageView = mEmbeddedView.getOsdView();
            mEmbeddedView.showInfoWindow(mShowImageInfo);
            mSurfaceView = mEmbeddedView.getSurfaceView();
            Log.d(TAG, "mSurfaceView and mOsdImageView is ready");
            surfaceview.setFocusable(false);
            bindSurface(mSurfaceView.getHolder());
        }, surfaceview.getWidth(), surfaceview.getHeight());

    }

    public SurfaceView getSurfaceView() {
        return mSurfaceView;
    }

    public int setRotate(int degrees) {
        return setRotate(degrees, null);
    }

    public int setRotate(int degrees, Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.rotate(degrees).commit();
        } else {
            sendRequest(WorkHandler.WHAT_ROTATE, requestParams -> {
                requestParams.setFinishCallback(finishCallback);
                int exifRotation = getJpgExifOrientationRotate(mImageFilePath);
                requestParams.setRotateDegree(degrees + exifRotation);
                requestParams.setRedraw(true);
            });
        }

        return 0;
    }

    private void sendRequest(int what, Consumer<RequestParams> consumer) {
        sendRequest(what, consumer, 0);
    }

    private void sendRequest(int what, Consumer<RequestParams> consumer, long delayMs) {
        if (mWorkHandler == null || mWorkThread == null || !mWorkThread.isAlive()) {
            Log.w(TAG, "ImagePlayer has not inited");
            return;
        }

        RequestParams requestParams = new RequestParams();
        if (consumer != null) {
            consumer.accept(requestParams);
        }

        Message message = mWorkHandler.obtainMessage(what, requestParams);
        if (delayMs > 0) {
            mWorkHandler.sendMessageDelayed(message, delayMs);
        } else {
            message.sendToTarget();
        }
    }

    public int setScale(float sx, float sy) {
        return setScale(sx, sy, null);
    }

    public int setScale(float sx, float sy, Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.scale(sx, sy).commit();
        } else {
            sendRequest(WorkHandler.WHAT_SCALE, requestParams -> {
                requestParams.setScaleX(sx);
                requestParams.setScaleY(sy);
                requestParams.setFinishCallback(finishCallback);
                requestParams.setRedraw(true);
            });
        }
        return 0;
    }

    public int setCropScale(int x, int y, int width, int height) {
        return setCropScale(x, y, width, height, null);
    }

    public int setCropScale(int x, int y, int width, int height, Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.setCropScale(new Rect(x, y, x + width, y + height)).commit();
        } else {
            sendRequest(WorkHandler.WHAT_CROP_SCALE, requestParams -> {
                requestParams.setCrop(new Rect(x, y, x + width, y + height));
                requestParams.setFinishCallback(finishCallback);
                requestParams.setRedraw(true);
            });
        }
        return 0;
    }

    public int setTranslate(int xpos, int ypos) {
        return setTranslate(xpos, ypos, null);
    }

    public int setTranslate(int xpos, int ypos, Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.translate(xpos, ypos).commit();
        } else {
            sendRequest(WorkHandler.WHAT_TRANSLATE, requestParams -> {
                int[] limits = getTranslateLimits();
                int maxX = (limits != null && limits.length >= 2) ? limits[0] : Integer.MAX_VALUE;
                int maxY = (limits != null && limits.length >= 2) ? limits[1] : Integer.MAX_VALUE;
                int clampedX = Math.max(-maxX, Math.min(xpos, maxX));
                int clampedY = Math.max(-maxY, Math.min(ypos, maxY));
                Log.d(TAG, "setTranslate: in=(" + xpos + "," + ypos + ") limits=[" + maxX + "," + maxY + "] use=(" + clampedX + "," + clampedY + ")");

                requestParams.setTranslateX(clampedX);
                requestParams.setTranslateY(clampedY);
                requestParams.setFinishCallback(finishCallback);
                requestParams.setRedraw(true);
            });
        }
        return 0;
    }

    public void restore() {
        restore(null);
    }

    public void restore(Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.resetTransform().commit();
        } else {
            sendRequest(WorkHandler.WHAT_RESTORE, requestParams ->
                    requestParams.setFinishCallback(finishCallback));
        }
    }

    /**
     * Instead of setRotate(int degrees)
     */
    @Deprecated
    public int setRotateScale(int degrees, float sx, float sy) {
        return setRotateScale(degrees, sx, sy, null);
    }

    /**
     * Instead of setRotate(int degrees)
     */
    @Deprecated
    public int setRotateScale(int degrees, float sx, float sy, Runnable finishCallback) {
        if (mIsShowToOsd) {
            mOsdImageView.rotate(degrees)
                    .scale(sx, sy)
                    .commit();
        } else {
            sendRequest(WorkHandler.WHAT_ROTATE_SCALE, requestParams -> {
                requestParams.setScaleX(sx);
                requestParams.setScaleY(sy);
                requestParams.setFinishCallback(finishCallback);
                int exifRotation = getJpgExifOrientationRotate(mImageFilePath);
                requestParams.setRotateDegree(degrees + exifRotation);
                requestParams.setRedraw(true);
            });
        }
        return 0;
    }

    public boolean isPlaying() {
        return mStatus == Status.PLAYING;
    }

    public void unbindSurface() {
        bindSurface = false;
        mWorkHandler.post(() -> nativeUnbindSurface());
    }

    private boolean checkVideoAxis() {
        SystemControlManager mSystemControlManager = SystemControlManager.getInstance();
        String deviceoutput = mSystemControlManager.readSysFs(AXIS);
        if (deviceoutput != null && !deviceoutput.isEmpty()) {
            Log.d(TAG, "checkVideoAxis" + deviceoutput);
            String[] axisStr = deviceoutput.split("x");
            if (axisStr.length < 2) return false;
            try {
                mScreenWidth = Integer.parseInt(axisStr[0]);
                mScreenHeight = Integer.parseInt(axisStr[1]);
                return true;
            } catch (Exception ex) {
                return false;
            }
        }
        return false;

    }

    public void initPlayer(Context context) {
        if (mWorkHandler == null || mWorkThread == null || !mWorkThread.isAlive()) {
            mWorkThread = new HandlerThread("worker", Process.THREAD_PRIORITY_VIDEO);
            mWorkThread.start();
            mWorkHandler = new WorkHandler(mWorkThread.getLooper());
        }

        if (!checkVideoAxis()) {
            initParam();
        } else {
            initVideoParam();
        }
        mContext = context;
    }

    public void stop() {
        if (mStatus == Status.PLAYING) {
            mWorkHandler.removeMessages(WorkHandler.WHAT_ROTATE);
            mWorkHandler.removeMessages(WorkHandler.WHAT_ROTATE_SCALE);
            mWorkHandler.removeMessages(WorkHandler.WHAT_DECODE);
            mWorkHandler.removeMessages(WorkHandler.WHAT_SHOW_FRAME);
            Log.d(TAG, "stop");
            mNetImageLoader.end();
        }
        if (bindSurface) {
            unbindSurface();
        }
        mWorkThread.quitSafely();
        mStatus = Status.STOPPED;
        mOsdImageView = null;
        mBitmap = null;
    }

    public void release() {
        Log.d(TAG, "release");
        mStatus = Status.IDLE;

        Log.d(TAG, "release bmp info handler end");
        sendRequest(WorkHandler.WHAT_RELEASE, null);
    }

    public int getMxW() {
        return mScreenWidth;
    }

    public int getMxH() {
        return mScreenHeight;
    }

    public int getBmpWidth() {
        if (mBmpInfoHandler != null) {
            return mBmpInfoHandler.getBmpWidth();
        }
        return 0;
    }

    public int getBmpHeight() {
        if (mBmpInfoHandler != null)
            return mBmpInfoHandler.getBmpHeight();
        return 0;

    }

    public enum Status {PREPARED, PLAYING, STOPPED, IDLE}

    public interface PrepareReadyListener {
        void netImageLoading(String curUri);

        void netImageLoaded(String curUri);

        void Prepared(String curUri);

        void played(String curUri);

        void playerr(String curUri);
    }

    public static boolean getProperties(String key, boolean def) {
        boolean defVal = def;
        try {
            Class properClass = Class.forName("android.os.SystemProperties");
            Method getMethod = properClass.getMethod("getBoolean", String.class, boolean.class);
            defVal = (boolean) getMethod.invoke(null, key, def);
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            Log.d(TAG, "getProperty:" + key + " defVal:" + defVal);
            return defVal;
        }
    }

    public static int getProperties(String key, int def) {
        int defVal = def;
        try {
            Class properClass = Class.forName("android.os.SystemProperties");
            Method getMethod = properClass.getMethod("getInt", String.class, int.class);
            defVal = (int) getMethod.invoke(null, key, def);
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            Log.d(TAG, "getProperty:" + key + " defVal:" + defVal);
            return defVal;
        }
    }

    public static String getProperties(String key, String def) {
        String defVal = def;
        try {
            Class properClass = Class.forName("android.os.SystemProperties");
            Method getMethod = properClass.getMethod("get", String.class, String.class);
            defVal = (String) getMethod.invoke(null, key, def);
        } catch (Exception ex) {
            ex.printStackTrace();
        } finally {
            Log.d(TAG, "getProperty:" + key + " defVal:" + defVal);
            return defVal;
        }
    }


    public native static void nativeReset();

    public native static void nativeRestore();

    public native static void nativeRelease();

    public native static int nativeScale(float sx, float sy, boolean redraw);

    public native static int nativeShow(long bmphandler, int fit, int ori, boolean isMovie);

    public native static int nativeRotate(int ori, boolean redraw);

    public native static int nativeTranslate(float x, float y, boolean redraw);

    private native static int nativeSetCropScale(int left, int top, int right, int bottom, boolean redraw);

    public native static int nativeRotateScaleCrop(int ori, float sx, float sy, boolean redraw);

    public native static int updateWindowSize(int width, int height);

    private native void bindSurface(Surface surface, int surfaceWidth, int surfaceHeight, boolean usingYuv444);

    private native void nativeUnbindSurface();

    private native int initParam();

    private native int initVideoParam();

    public native static int[] nativeGetTranslateLimits();

    public native static int[] nativeGetCurrentTranslate();
}

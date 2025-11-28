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
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemProperties;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.PixelCopy;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Use MediaCodec API for JPEG hardware decoding
 * Supports direct output to SurfaceView or ImageReader
 */
public  class MediaCodecImageDecoder {
    private static final String TAG = "MediaCodecImageDecoder";
    private static final String MIME_TYPE_JPEG = "image/jpeg";
    private static final int TIMEOUT_US = 10000*100; // 10ms timeout

    // System property: control whether to output directly to Surface
    public static final String PROP_DIRECT_SURFACE_OUTPUT = "debug.imageplayer.direct_surface";

    private static final String PROP_DUMP_YUV = "debug.imageplayer.dump_yuv";
    private static final String PROP_DUMP_DIR = "debug.imageplayer.dump_dir";

    private MediaCodec mDecoder;

    private Surface mSurface;
    private Surface mTargetSurface;
    private SurfaceView mSurfaceView;
    private boolean mIsReleased = false;
    private long mYuvDataPtr = 0L;
    private boolean mDirectSurfaceMode = false;
    // Whether to force ByteBuffer output mode (no Surface bound)
    private boolean mForceByteBuffer = false;
    private int mOutputColorFormat = 0;
    private int mOutputWidth = 0;
    private int mOutputHeight = 0;
    /**
     * Check whether the file is JPEG format
     */
    public static boolean isJpegFile(String filePath) {
        if (filePath == null) return false;

        String lowerPath = filePath.toLowerCase();
        if (lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg")) {
            return true;
        }

        // Check file header
        try (FileInputStream fis = new FileInputStream(filePath)) {
            byte[] header = new byte[2];
            if (fis.read(header) == 2) {
                // JPEG file header: FF D8
                return (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8;
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to read file header: " + filePath, e);
        }

        return false;
    }


    public Bitmap decodeJpeg(String filePath, int maxWidth, int maxHeight) {
        return decodeJpeg(filePath, maxWidth, maxHeight, false);
    }

    public Bitmap decodeJpeg(String filePath, int maxWidth, int maxHeight, boolean outputYuv) {
        return decodeJpeg(filePath, maxWidth, maxHeight, outputYuv, null);
    }


    /**
     * Decode JPEG via MediaCodec, support direct output to SurfaceView
     * @param filePath JPEG file path
     * @param maxWidth maximum width
     * @param maxHeight maximum height
     * @param outputYuv output YUV directly without converting to RGB
     * @param surfaceView target SurfaceView; if null use ImageReader
     */
    public Bitmap decodeJpeg(String filePath, int maxWidth, int maxHeight, boolean outputYuv, SurfaceView surfaceView) {
        if (!isJpegFile(filePath)) {
            Log.w(TAG, "Not a JPEG file: " + filePath);
            return null;
        }

        File file = new File(filePath);
        if (!file.exists() || !file.canRead()) {
            Log.e(TAG, "File not accessible: " + filePath);
            return null;
        }

        // Check whether direct Surface output is enabled
        mDirectSurfaceMode = ImagePlayer.getProperties(PROP_DIRECT_SURFACE_OUTPUT, false);
        if (mDirectSurfaceMode && surfaceView != null) {
            mSurfaceView = surfaceView;
            mTargetSurface = surfaceView.getHolder().getSurface();
            boolean valid = (mTargetSurface != null && mTargetSurface.isValid());
            if (!valid) {
                for (int i = 0; i < 50 && (mTargetSurface == null || !mTargetSurface.isValid()); i++) {
                    try { Thread.sleep(10); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    mTargetSurface = mSurfaceView.getHolder().getSurface();
                }
                valid = (mTargetSurface != null && mTargetSurface.isValid());
            }
            Log.d(TAG, "Direct surface output enabled for: " + filePath + ", surfaceValid=" + valid);
        } else {
            mSurfaceView = null;
            mTargetSurface = null;
            Log.d(TAG, "Using ImageReader mode for: " + filePath);
        }

        Log.d(TAG, "Starting MediaCodec JPEG decode: " + filePath +
              ", directSurface=" + mDirectSurfaceMode);

        try {
            return decodeWithMediaCodec(filePath, maxWidth, maxHeight, outputYuv);
        } catch (Exception e) {
            Log.e(TAG, "MediaCodec decode failed for: " + filePath, e);
            return null;
        }
    }

    private Bitmap decodeWithMediaCodec(String filePath, int maxWidth, int maxHeight, boolean outputYuv) throws IOException {
        // 1. Read JPEG file data
        byte[] jpegData = readJpegFile(filePath);
        if (jpegData == null) {
            Log.e(TAG, "Failed to read JPEG file: " + filePath);
            return null;
        }

        Log.d(TAG, "Read JPEG file, size: " + jpegData.length + " bytes");

        // 2. Parse JPEG header to get image size
        int[] dimensions = parseJpegDimensions(jpegData);
        if (dimensions == null) {
            Log.e(TAG, "Failed to parse JPEG dimensions");
            return null;
        }

        int width = dimensions[0];
        int height = dimensions[1];
        Log.d(TAG, "Original image size: " + width + "x" + height);

        // 3. Compute output size
        int outputWidth = width;
        int outputHeight = height;

        Log.d(TAG, "Output image size: " + outputWidth + "x" + outputHeight);
        // Decide via property whether to enable ByteBuffer/OutputImage mode without Surface
        mForceByteBuffer = !mDirectSurfaceMode;
        Log.d(TAG, "Force ByteBuffer mode: " + mForceByteBuffer);

        // 4. Create Surface
        if (mDirectSurfaceMode && mTargetSurface != null && mTargetSurface.isValid()) {
            // Direct output to SurfaceView
            mSurface = mTargetSurface;
            //mImageReader = null;
            if (mSurfaceView != null) {
                final int fw = outputWidth;
                final int fh = outputHeight;
                mSurfaceView.post(() -> {
                    try {
                        mSurfaceView.getHolder().setFixedSize(fw, fh);
                        Log.d(TAG, "Set SurfaceView fixed size: " + fw + "x" + fh);
                    } catch (Exception e) {
                        Log.w(TAG, "setFixedSize failed", e);
                    }
                });
            }
            Log.d(TAG, "Using direct surface output to SurfaceView, surfaceValid=" + (mSurface != null && mSurface.isValid()));
        } else {
            if (mForceByteBuffer) {
                // Allow direct output mode without Surface (OutputImage/OutputBuffer)
                //mImageReader = null;
                mSurface = null;
                mTargetSurface = null;
                mDirectSurfaceMode = false;
                Log.d(TAG, "Using ByteBuffer/OutputImage mode (no Surface)");
            } else {
                Log.e(TAG, "No SurfaceView provided; and ByteBuffer mode disabled. Cannot render.");
                return null;
            }
        }

        // 5. Create MediaCodec decoder
        mDecoder = MediaCodec.createDecoderByType(MIME_TYPE_JPEG);

        // 6. Configure decoder
        Log.d(TAG, "configcodec format:"+outputWidth+"x"+ outputHeight);
        MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE_JPEG, outputWidth, outputHeight);
        // With Surface output, do not set KEY_COLOR_FORMAT; for ByteBuffer declare YUV420Flexible
        if (mForceByteBuffer) {
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            mSurface = null;
        }

        mDecoder.configure(format, mSurface, null, 0);
        if (mSurface != null) {
            mDecoder.setOutputSurface(mSurface);
        }
        mDecoder.start();

        // 7. Run decode
        return performDecode(jpegData, outputYuv);
    }

    private byte[] readJpegFile(String filePath) {
        try {
            File file = new File(filePath);
            byte[] data = new byte[(int) file.length()];

            try (FileInputStream fis = new FileInputStream(file)) {
                int bytesRead = 0;
                int totalBytesRead = 0;

                while (totalBytesRead < data.length) {
                    bytesRead = fis.read(data, totalBytesRead, data.length - totalBytesRead);
                    if (bytesRead == -1) {
                        break;
                    }
                    totalBytesRead += bytesRead;
                }

                if (totalBytesRead != data.length) {
                    Log.w(TAG, "File size mismatch: expected " + data.length + ", read " + totalBytesRead);
                }

                return data;
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed to read JPEG file: " + filePath, e);
            return null;
        }
    }

    private int[] parseJpegDimensions(byte[] data) {
        // Standard JPEG dimension parsing: scan SOF (Start Of Frame) to read width/height
        if (data == null || data.length < 4) {
            Log.w(TAG, "parseJpegDimensions: invalid data");
            return new int[]{1920, 1080};
        }

        int i = 0;
        // SOI: 0xFF 0xD8
        if ((data[i] & 0xFF) != 0xFF || (data[i + 1] & 0xFF) != 0xD8) {
            Log.w(TAG, "parseJpegDimensions: not JPEG SOI, using default");
            return new int[]{1920, 1080};
        }
        i += 2;

        while (i + 3 < data.length) {
            // Skip 0xFF padding bytes
            while (i < data.length && (data[i] & 0xFF) == 0xFF) i++;
            if (i >= data.length) break;

            int marker = data[i] & 0xFF;
            i++;

            // Standalone markers without length: SOI(0xD8), EOI(0xD9), RSTn(0xD0-0xD7)
            if (marker == 0xD8 || marker == 0xD9 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }

            if (i + 1 >= data.length) break;
            int segLen = ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
            i += 2;

            if (segLen < 2 || i + segLen - 2 > data.length) {
                Log.w(TAG, "parseJpegDimensions: invalid segment length " + segLen);
                break;
            }

            // SOF marker set (contains width/height)
            boolean isSOF =
                    marker == 0xC0 || marker == 0xC1 || marker == 0xC2 || marker == 0xC3 ||
                    marker == 0xC5 || marker == 0xC6 || marker == 0xC7 ||
                    marker == 0xC9 || marker == 0xCA || marker == 0xCB ||
                    marker == 0xCD || marker == 0xCE || marker == 0xCF;

            if (isSOF) {
                // SOF segment structure: [len(2)] [precision(1)] [height(2)] [width(2)] ...
                if (segLen >= 7) {
                    int height = ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
                    int width  = ((data[i + 3] & 0xFF) << 8) | (data[i + 4] & 0xFF);
                    if (width > 0 && height > 0) {
                        return new int[]{width, height};
                    }
                }
                Log.w(TAG, "parseJpegDimensions: SOF found but invalid size, using default");
                break;
            }

            // Skip other segments (APPx, DQT, DHT, SOS, etc.)
            i += segLen - 2;
        }

        Log.w(TAG, "parseJpegDimensions: SOF not found, using default");
        return new int[]{3840, 2160};
    }

    private Bitmap performDecode(byte[] jpegData, boolean outputYuv) throws IOException {
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        boolean inputEOS = false;
        boolean outputEOS = false;
        Bitmap resultBitmap = null;
        int inputDataOffset = 0;

        while (!outputEOS) {
            // Input JPEG data
            if (!inputEOS) {
                int inputBufferIndex = mDecoder.dequeueInputBuffer(TIMEOUT_US);
                if (inputBufferIndex >= 0) {
                    ByteBuffer inputBuffer = mDecoder.getInputBuffer(inputBufferIndex);
                    inputBuffer.clear();

                    int remainingData = jpegData.length - inputDataOffset;
                    if (remainingData > 0) {
                        int chunkSize = Math.min(remainingData, inputBuffer.capacity());
                        inputBuffer.put(jpegData, inputDataOffset, chunkSize);

                        long presentationTimeUs = 0;
                        int flags = 0;

                        inputDataOffset += chunkSize;
                        if (inputDataOffset >= jpegData.length) {
                            flags = MediaCodec.BUFFER_FLAG_END_OF_STREAM;
                            inputEOS = true;
                            Log.d(TAG, "Input EOS reached, total data sent: " + inputDataOffset);
                        }

                        mDecoder.queueInputBuffer(inputBufferIndex, 0, chunkSize, presentationTimeUs, flags);
                        Log.d(TAG, "Queued input buffer, size: " + chunkSize + ", flags: " + flags);
                    } else {
                        // No more data
                        mDecoder.queueInputBuffer(inputBufferIndex, 0, 0, 0,
                                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputEOS = true;
                        Log.d(TAG, "Input EOS reached (no more data)");
                    }
                }
            }

            // Handle output
            int outputBufferIndex = mDecoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US);
            if (outputBufferIndex >= 0) {
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputEOS = true;
                    Log.d(TAG, "Output EOS reached");
                }

                if (mSurface == null) {
                    // No Surface: try getOutputImage first, fallback to getOutputBuffer
                    Image outImage = null;
                    try {
                        outImage = mDecoder.getOutputImage(outputBufferIndex);
                        if (outImage != null) {

                            // Export three planes (Y, U, V) verbatim to a single .raw file (no header/metadata)
                            try {
                                boolean doDump = ImagePlayer.getProperties(PROP_DUMP_YUV, false);
                                if (doDump) {
                                    logImageInfo(outImage);
                                    String dir = ImagePlayer.getProperties(PROP_DUMP_DIR, "/sdcard/Download");
                                    dumpYuv420888Raw(outImage, dir);
                                }
                            } catch (Throwable dumpErr) {
                                Log.w(TAG, "dump raw image planes failed", dumpErr);
                            }
                            resultBitmap = createYuvBitmapWrapper(outImage);
                            if (resultBitmap != null) {
                                Log.d(TAG, "Successfully restore yuv data to native");
                            } else {
                                Log.w(TAG, "Failed to convert output image to bitmap");
                            }
                        } else {
                            Log.e(TAG, "Output Image is null");

                        }
                    } catch (Exception e) {
                        Log.w(TAG, "getOutputImage/getOutputBuffer failed", e);
                    } finally {
                        try {
                            if (outImage != null) {
                                outImage.close();
                            }
                        }    catch (Exception ignore) {

                        }
                        // Do not render to Surface
                        mDecoder.releaseOutputBuffer(outputBufferIndex, false);
                    }
                    outputEOS = true;
                    break;
                } else {

                    Log.d(TAG, "Release output buffer " + outputBufferIndex + " for render, pts=" + bufferInfo.presentationTimeUs);
                    mDecoder.releaseOutputBuffer(outputBufferIndex, true);
                }

                if (mDirectSurfaceMode && mTargetSurface != null) {

                    Log.d(TAG, "Frame rendered directly to SurfaceView");
                    // Create a placeholder Bitmap indicating direct rendering to Surface
                    resultBitmap = createDirectSurfacePlaceholder();
                    break;
                } else {

                    Log.d(TAG, "Rendered to Surface;");
                }
            } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat newFormat = mDecoder.getOutputFormat();
                Log.d(TAG, "Output format changed: " + newFormat);
                try {
                    mOutputColorFormat = newFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT);
                } catch (Exception ignore) {}
                try {
                    mOutputWidth = newFormat.getInteger(MediaFormat.KEY_WIDTH);
                    mOutputHeight = newFormat.getInteger(MediaFormat.KEY_HEIGHT);
                } catch (Exception ignore) {}
            }
        }

        return resultBitmap;
    }

    private Bitmap createYuvBitmapWrapper(Image image) {
        Log.d(TAG, "createYuvBitmapWrapper: begin, format=" + image.getFormat()
                + ", size=" + image.getWidth() + "x" + image.getHeight());
        if (image.getFormat() != ImageFormat.YUV_420_888) {
            Log.e(TAG, "Unsupported image format for YUV wrapper: " + image.getFormat());
            return null;
        }

        Image.Plane[] planes = image.getPlanes();
        if (planes.length != 3) {
            Log.e(TAG, "Invalid plane count for YUV wrapper: " + planes.length);
            return null;
        }

        int width = image.getWidth();
        int height = image.getHeight();

        YuvImageData yuvData = extractYuvData(image);
        if (yuvData == null) {
            Log.e(TAG, "Failed to extract YUV data");
            return null;
        }

        // only used to check not null and pass width and height
        Bitmap yuvBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);


        try {
            mYuvDataPtr = storeYuvDataToNativeExt(
                    yuvData.yData, yuvData.uData, yuvData.vData,
                    width, height,
                    yuvData.yRowStride, yuvData.uRowStride, yuvData.vRowStride,
                    yuvData.uPixelStride, yuvData.vPixelStride
            );
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "storeYuvDataToNativeExt not found, fallback to legacy JNI", e);
            mYuvDataPtr = storeYuvDataToNative(
                    yuvData.yData, yuvData.uData, yuvData.vData,
                    width, height, yuvData.yRowStride, yuvData.uRowStride
            );
        }
        if (mYuvDataPtr != 0) {
            Log.d(TAG, "Created YUV bitmap wrapper: " + width + "x" + height +
                  ", yuvPtr=0x" + Long.toHexString(mYuvDataPtr));
        }

        return yuvBitmap;
    }

    /**
     * Extract YUV data from Image
     */
    private YuvImageData extractYuvData(Image image) {
        Image.Plane[] planes = image.getPlanes();
        Image.Plane yPlane = planes[0];
        Image.Plane uPlane = planes[1];
        Image.Plane vPlane = planes[2];
        try {
            Log.d(TAG, "extractYuvData: strides y/u/v = "
                    + yPlane.getRowStride() + "/"
                    + uPlane.getRowStride() + "/"
                    + vPlane.getRowStride()
                    + ", pixelStride u/v = "
                    + uPlane.getPixelStride() + "/"
                    + vPlane.getPixelStride());
            Log.d(TAG, "extractYuvData: remaining y/u/v = "
                    + yPlane.getBuffer().remaining() + "/"
                    + uPlane.getBuffer().remaining() + "/"
                    + vPlane.getBuffer().remaining());
        } catch (Exception e) {
            Log.w(TAG, "extractYuvData: log plane info failed", e);
        }

        // Use duplicate().clear() to ensure position=0, limit=capacity; and estimate size as stride*height
        ByteBuffer yDup = yPlane.getBuffer().duplicate();
        yDup.clear();
        ByteBuffer uDup = uPlane.getBuffer().duplicate();
        uDup.clear();
        ByteBuffer vDup = vPlane.getBuffer().duplicate();
        vDup.clear();

        int yRowStride = yPlane.getRowStride();
        int uRowStride = uPlane.getRowStride();
        int vRowStride = vPlane.getRowStride();
        int uPixelStride = uPlane.getPixelStride();
        int vPixelStride = vPlane.getPixelStride();

        int h = image.getHeight();
        int halfH = h / 2;

        int yExpected = Math.max(0, yRowStride * h);
        int uExpected = Math.max(0, uRowStride * halfH);
        int vExpected = Math.max(0, vRowStride * halfH);

        int yReadable = Math.min(yDup.remaining(), yExpected);
        int uReadable = Math.min(uDup.remaining(), uExpected);
        int vReadable = Math.min(vDup.remaining(), vExpected);

        byte[] yData = new byte[yReadable];
        byte[] uData = new byte[uReadable];
        byte[] vData = new byte[vReadable];

        if (yReadable > 0) yDup.get(yData, 0, yReadable);
        if (uReadable > 0) uDup.get(uData, 0, uReadable);
        if (vReadable > 0) vDup.get(vData, 0, vReadable);

        return new YuvImageData(
                yData, uData, vData,
                yRowStride, uRowStride, vRowStride,
                uPixelStride, vPixelStride
        );
    }

    /**
     * Create placeholder Bitmap for direct Surface output
     */
    // Debug helper: print Image planes/strides/pixel stride details (YUV alignment/interleave depends on it)
    private void logImageInfo(Image img) {
        try {
            int fmt = img.getFormat();
            int iw = img.getWidth();
            int ih = img.getHeight();
            Image.Plane[] ps = img.getPlanes();
            Log.d(TAG, "ImageInfo: format=" + fmt + " (expect YUV_420_888=35), size=" + iw + "x" + ih
                    + ", planes=" + (ps == null ? -1 : ps.length)
                    + ", codecOutColor=" + mOutputColorFormat + " (YUV420Flexible=2135033992)");
            if (ps != null) {
                for (int i = 0; i < ps.length; i++) {
                    int rs = 0, px = 0, rem = 0;
                    try { rs = ps[i].getRowStride(); } catch (Throwable ignore) {}
                    try { px = ps[i].getPixelStride(); } catch (Throwable ignore) {}
                    try { rem = ps[i].getBuffer().remaining(); } catch (Throwable ignore) {}
                    Log.d(TAG, "  plane[" + i + "]: rowStride=" + rs + ", pixelStride=" + px + ", remaining=" + rem);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "logImageInfo failed", e);
        }
    }

    // Write the Image's three plane data in Y, U, V order(U V is interleaved,NV12) verbatim to a single .raw file; no header/metadata
    private void dumpYuv420888Raw(Image img, String outDir) {
        if (img == null || img.getFormat() != ImageFormat.YUV_420_888) {
            Log.w(TAG, "dumpYuv420888Raw: invalid image format=" + (img == null ? -1 : img.getFormat()));
            return;
        }
        Image.Plane[] planes = img.getPlanes();
        if (planes == null || planes.length < 3) {
            Log.w(TAG, "dumpYuv420888Raw: invalid planes");
            return;
        }
        int width = img.getWidth();
        int height = img.getHeight();

        File dir = new File(outDir);
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "dump dir create failed: " + outDir);
        }
        long ts = System.currentTimeMillis();
        String base = String.format(java.util.Locale.US, "IMG_%dx%d_%d", width, height, ts);
        File fRaw = new File(dir, base + ".raw");

        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(fRaw)) {
            for (int i = 0; i < 3; i++) {
                ByteBuffer buf = planes[i].getBuffer();
                if (buf == null) continue;
                int remaining = buf.remaining();
                byte[] tmp = new byte[remaining];
                buf.get(tmp);
                fos.write(tmp);
            }
            fos.flush();
            Log.d(TAG, "dump raw image planes: wrote " + fRaw.getAbsolutePath() + "(Y/U V interleaved,NV12, no header)");
        } catch (Exception e) {
            Log.w(TAG, "dumpYuv420888Raw: write failed", e);
        }
    }

    private Bitmap createDirectSurfacePlaceholder() {
        // Create a 1x1 placeholder Bitmap indicating content has been rendered directly to Surface
        Bitmap placeholder = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        placeholder.setPixel(0, 0, 0xFF000000); // Black pixel
        Log.d(TAG, "Created direct surface placeholder bitmap");
        return placeholder;
    }


    public long getYuvDataPointer() {
        return mYuvDataPtr;
    }

    /**
     * YUV image data structure
     */
    private static class YuvImageData {
        byte[] yData;
        byte[] uData;
        byte[] vData;
        int yRowStride;
        int uRowStride;
        int vRowStride;
        int uPixelStride;
        int vPixelStride;

        YuvImageData(byte[] y, byte[] u, byte[] v,
                     int yRowStride, int uRowStride, int vRowStride,
                     int uPixelStride, int vPixelStride) {
            this.yData = y;
            this.uData = u;
            this.vData = v;
            this.yRowStride = yRowStride;
            this.uRowStride = uRowStride;
            this.vRowStride = vRowStride;
            this.uPixelStride = uPixelStride;
            this.vPixelStride = vPixelStride;
        }
    }

    /**
     *
     * return native point
     */
    private native long storeYuvDataToNative(byte[] yData, byte[] uData, byte[] vData,
                                           int width, int height, int yStride, int uvStride);


    private native long storeYuvDataToNativeExt(byte[] yData, byte[] uData, byte[] vData,
                                               int width, int height,
                                               int yRowStride, int uRowStride, int vRowStride,
                                               int uPixelStride, int vPixelStride);

    public void release() {
        if (mIsReleased) return;

        try {
            if (mDecoder != null) {
                mDecoder.stop();
                mDecoder.release();
                mDecoder = null;
            }
        } catch (Exception e) {
            Log.w(TAG, "Error releasing decoder", e);
        }

        if (mSurface != null && mSurface != mTargetSurface) {
            // Only release the Surface we created, not the Surface from the external SurfaceView
            mSurface.release();
            mSurface = null;
        }

        mTargetSurface = null;
        mDirectSurfaceMode = false;

        mIsReleased = true;
        Log.d(TAG, "MediaCodec resources released");
    }

    /**
     * Check whether MediaCodec supports JPEG decoding
     */
    public static boolean isMediaCodecSupported() {
        try {
            MediaCodec codec = MediaCodec.createDecoderByType(MIME_TYPE_JPEG);
            codec.release();
            return true;
        } catch (Exception e) {

            Log.w(TAG, "MediaCodec JPEG decoder not available: " + e.getClass().getSimpleName() + " - " + e.getMessage());
            return false;
        }
    }

}

package com.tencent.qqnt.patch.modules.chat;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;

import com.tencent.qqnt.patch.util.PLog;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Android SDK / Java 实现的 WebM (VP8/VP9/AV1 + BlockAdditions Alpha) 转透明 GIF89a 与首帧工具。
 */
final class TgStickerWebmConverter {

    private static final String TAG = "TgStickerWebm";
    private static final int MAX_OUTPUT_DIM = 160;
    private static final long MIN_FRAME_INTERVAL_US = 80_000L; // ~12.5fps 上限
    private static final long MAX_DURATION_US = 5_000_000L;    // 最长抽取前 5 秒
    private static final int MAX_FRAMES = 32;
    private static final int MAX_WEBM_BYTES = 16 * 1024 * 1024;
    private static final int ALPHA_THRESHOLD = 112;

    private TgStickerWebmConverter() {}

    static boolean convertToGif(File webmFile, File outGifFile) {
        if (webmFile == null || !webmFile.isFile() || webmFile.length() <= 0 || outGifFile == null) {
            return false;
        }
        File parent = outGifFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        DecodedSequence seq = decodeWebmFrames(webmFile, false);
        if (seq == null || seq.frames.isEmpty()) {
            seq = decodeViaMetadataRetriever(webmFile, false);
        }
        if (seq == null || seq.frames.isEmpty() || seq.width <= 0 || seq.height <= 0) {
            PLog.w(TAG, "解码 WebM 无有效帧: " + webmFile.getName());
            return false;
        }

        File tmpFile = new File(outGifFile.getAbsolutePath() + ".tmp." + Thread.currentThread().getId());
        try {
            try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(tmpFile), 32768)) {
                encodeTransparentGif(seq, bos);
                bos.flush();
            }
            if (tmpFile.length() <= 0) {
                tmpFile.delete();
                return false;
            }
            if (outGifFile.exists()) {
                outGifFile.delete();
            }
            if (!tmpFile.renameTo(outGifFile)) {
                copyFile(tmpFile, outGifFile);
                tmpFile.delete();
            }
            return outGifFile.exists() && outGifFile.length() > 0;
        } catch (Throwable t) {
            PLog.w(TAG, "转换 GIF 失败: " + webmFile.getName() + ", " + t.getMessage());
            tmpFile.delete();
            return false;
        }
    }

    static boolean extractFirstFramePng(File webmFile, File outPngFile) {
        if (webmFile == null || !webmFile.isFile() || webmFile.length() <= 0 || outPngFile == null) {
            return false;
        }
        File parent = outPngFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        DecodedSequence seq = decodeWebmFrames(webmFile, true);
        if (seq == null || seq.frames.isEmpty()) {
            seq = decodeViaMetadataRetriever(webmFile, true);
        }
        if (seq == null || seq.frames.isEmpty() || seq.width <= 0 || seq.height <= 0) {
            return false;
        }

        File tmpFile = new File(outPngFile.getAbsolutePath() + ".tmp." + Thread.currentThread().getId());
        Bitmap bmp = null;
        try {
            DecodedFrame first = seq.frames.get(0);
            bmp = Bitmap.createBitmap(first.argb, seq.width, seq.height, Bitmap.Config.ARGB_8888);
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 92, fos)) {
                    tmpFile.delete();
                    return false;
                }
                fos.flush();
            }
            if (outPngFile.exists()) {
                outPngFile.delete();
            }
            if (!tmpFile.renameTo(outPngFile)) {
                copyFile(tmpFile, outPngFile);
                tmpFile.delete();
            }
            return outPngFile.exists() && outPngFile.length() > 0;
        } catch (Throwable t) {
            PLog.w(TAG, "提取首帧失败: " + webmFile.getName() + ", " + t.getMessage());
            tmpFile.delete();
            return false;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        byte[] buf = new byte[16384];
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            int n;
            while ((n = fis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        }
    }

    // ==================== WebM 解析与 MediaCodec 双路解码 ====================

    private static final class WebmFrame {
        long origPtsUs;
        long decodePtsUs;
        byte[] mainData;
        byte[] alphaData;
    }

    private static final class WebmTrack {
        int videoTrackNumber = -1;
        String mime = "video/x-vnd.on2.vp9";
        int width;
        int height;
        boolean hasAlpha;
        long timecodeScaleNs = 1_000_000L;
        final List<WebmFrame> frames = new ArrayList<>();
    }

    private static final class DecodedFrame {
        final int[] argb;
        final int delayCs;

        DecodedFrame(int[] argb, int delayCs) {
            this.argb = argb;
            this.delayCs = delayCs;
        }
    }

    private static final class DecodedSequence {
        final int width;
        final int height;
        final List<DecodedFrame> frames;

        DecodedSequence(int width, int height, List<DecodedFrame> frames) {
            this.width = width;
            this.height = height;
            this.frames = frames;
        }
    }

    private static DecodedSequence decodeWebmFrames(File webmFile, boolean firstFrameOnly) {
        if (webmFile.length() > MAX_WEBM_BYTES) {
            return null;
        }
        byte[] fileData;
        try {
            fileData = readAllBytes(webmFile);
        } catch (Throwable t) {
            return null;
        }

        WebmTrack track = WebmParser.parse(fileData);
        if (track == null || track.frames.isEmpty() || track.width <= 0 || track.height <= 0) {
            return null;
        }

        int srcW = track.width;
        int srcH = track.height;
        int maxDim = Math.max(srcW, srcH);
        int outW = srcW;
        int outH = srcH;
        if (maxDim > MAX_OUTPUT_DIM) {
            float scale = MAX_OUTPUT_DIM / (float) maxDim;
            outW = Math.max(1, Math.round(srcW * scale));
            outH = Math.max(1, Math.round(srcH * scale));
        }

        List<WebmFrame> allFrames = track.frames;
        Set<Long> targetDecodePts = new HashSet<>();
        List<WebmFrame> keptMeta = new ArrayList<>();

        long lastDecodePts = -1L;
        long lastKeptOrigPts = -1L;
        for (int i = 0; i < allFrames.size(); i++) {
            WebmFrame wf = allFrames.get(i);
            long decPts = Math.max(0L, wf.origPtsUs);
            if (decPts <= lastDecodePts) {
                decPts = lastDecodePts + 1L;
            }
            wf.decodePtsUs = decPts;
            lastDecodePts = decPts;

            if (firstFrameOnly) {
                if (keptMeta.isEmpty()) {
                    keptMeta.add(wf);
                    targetDecodePts.add(decPts);
                }
                break;
            } else {
                if (wf.origPtsUs > MAX_DURATION_US && !keptMeta.isEmpty()) {
                    continue;
                }
                if (keptMeta.isEmpty() || (wf.origPtsUs - lastKeptOrigPts) >= MIN_FRAME_INTERVAL_US) {
                    if (keptMeta.size() < MAX_FRAMES) {
                        keptMeta.add(wf);
                        targetDecodePts.add(decPts);
                        lastKeptOrigPts = wf.origPtsUs;
                    }
                }
            }
        }

        if (keptMeta.isEmpty()) {
            return null;
        }

        int feedLimit = firstFrameOnly ? Math.min(allFrames.size(), 4) : allFrames.size();
        boolean useAlpha = track.hasAlpha;
        MediaCodec mainCodec = null;
        MediaCodec alphaCodec = null;

        try {
            mainCodec = createDecoder(track.mime, srcW, srcH);
            if (mainCodec == null) {
                return null;
            }
            if (useAlpha) {
                alphaCodec = createDecoder(track.mime, srcW, srcH);
                if (alphaCodec == null) {
                    useAlpha = false;
                }
            }

            Map<Long, int[]> rgbByPts = new HashMap<>(8);
            Map<Long, byte[]> alphaByPts = new HashMap<>(8);
            Map<Long, int[]> mergedByPts = new HashMap<>(keptMeta.size() * 2);

            MediaCodec.BufferInfo mainInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo alphaInfo = new MediaCodec.BufferInfo();

            int mainFeedIdx = 0;
            int alphaFeedIdx = 0;
            boolean mainInDone = false;
            boolean alphaInDone = !useAlpha;
            boolean mainOutDone = false;
            boolean alphaOutDone = !useAlpha;

            byte[] scratchY = null;
            byte[] scratchU = null;
            byte[] scratchV = null;
            byte[] scratchA = null;
            int totalPixels = outW * outH;

            long startMs = SystemClock.elapsedRealtime();
            int spin = 0;

            while ((!mainOutDone || !alphaOutDone) && spin < 600
                    && (SystemClock.elapsedRealtime() - startMs) < 8000L) {
                boolean progressed = false;

                if (!mainInDone) {
                    int inIdx = mainCodec.dequeueInputBuffer(0);
                    if (inIdx >= 0) {
                        progressed = true;
                        if (mainFeedIdx < feedLimit) {
                            WebmFrame wf = allFrames.get(mainFeedIdx++);
                            ByteBuffer inBuf = mainCodec.getInputBuffer(inIdx);
                            if (inBuf != null) {
                                inBuf.clear();
                                int len = Math.min(wf.mainData.length, inBuf.capacity());
                                inBuf.put(wf.mainData, 0, len);
                                mainCodec.queueInputBuffer(inIdx, 0, len, wf.decodePtsUs, 0);
                            } else {
                                mainCodec.queueInputBuffer(inIdx, 0, 0, wf.decodePtsUs, 0);
                            }
                        } else {
                            mainCodec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            mainInDone = true;
                        }
                    }
                }

                if (useAlpha && !alphaInDone) {
                    int inIdx = alphaCodec.dequeueInputBuffer(0);
                    if (inIdx >= 0) {
                        progressed = true;
                        while (alphaFeedIdx < feedLimit && allFrames.get(alphaFeedIdx).alphaData == null) {
                            alphaFeedIdx++;
                        }
                        if (alphaFeedIdx < feedLimit) {
                            WebmFrame wf = allFrames.get(alphaFeedIdx++);
                            ByteBuffer inBuf = alphaCodec.getInputBuffer(inIdx);
                            if (inBuf != null) {
                                inBuf.clear();
                                int len = Math.min(wf.alphaData.length, inBuf.capacity());
                                inBuf.put(wf.alphaData, 0, len);
                                alphaCodec.queueInputBuffer(inIdx, 0, len, wf.decodePtsUs, 0);
                            } else {
                                alphaCodec.queueInputBuffer(inIdx, 0, 0, wf.decodePtsUs, 0);
                            }
                        } else {
                            alphaCodec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            alphaInDone = true;
                        }
                    }
                }

                int outTimeoutUs = (!mainInDone || !alphaInDone) ? 0 : 1000;
                while (!mainOutDone) {
                    int outIdx = mainCodec.dequeueOutputBuffer(mainInfo, outTimeoutUs);
                    if (outIdx >= 0) {
                        progressed = true;
                        if ((mainInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            mainOutDone = true;
                        }
                        if (mainInfo.size > 0 && targetDecodePts.contains(mainInfo.presentationTimeUs)) {
                            Image img = null;
                            try {
                                img = mainCodec.getOutputImage(outIdx);
                                if (img != null) {
                                    Image.Plane[] planes = img.getPlanes();
                                    if (planes.length >= 3) {
                                        scratchY = ensurePlaneBytes(planes[0].getBuffer(), scratchY);
                                        scratchU = ensurePlaneBytes(planes[1].getBuffer(), scratchU);
                                        scratchV = ensurePlaneBytes(planes[2].getBuffer(), scratchV);
                                        int[] rgb = convertYuvImageToRgb(
                                                img, planes, scratchY, scratchU, scratchV, outW, outH
                                        );
                                        long pts = mainInfo.presentationTimeUs;
                                        if (!useAlpha) {
                                            for (int p = 0; p < totalPixels; p++) {
                                                rgb[p] = 0xFF000000 | (rgb[p] & 0x00FFFFFF);
                                            }
                                            mergedByPts.put(pts, rgb);
                                        } else {
                                            byte[] alpha = alphaByPts.remove(pts);
                                            if (alpha != null && alpha.length == totalPixels) {
                                                for (int p = 0; p < totalPixels; p++) {
                                                    rgb[p] = ((alpha[p] & 0xFF) << 24) | (rgb[p] & 0x00FFFFFF);
                                                }
                                                mergedByPts.put(pts, rgb);
                                            } else {
                                                rgbByPts.put(pts, rgb);
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (img != null) img.close();
                            }
                        }
                        mainCodec.releaseOutputBuffer(outIdx, false);
                        if (firstFrameOnly && (!mergedByPts.isEmpty() || (alphaOutDone && !rgbByPts.isEmpty()))) {
                            mainOutDone = true;
                            alphaOutDone = true;
                            break;
                        }
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        progressed = true;
                    }
                }

                while (useAlpha && !alphaOutDone) {
                    int outIdx = alphaCodec.dequeueOutputBuffer(alphaInfo, outTimeoutUs);
                    if (outIdx >= 0) {
                        progressed = true;
                        if ((alphaInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            alphaOutDone = true;
                        }
                        if (alphaInfo.size > 0 && targetDecodePts.contains(alphaInfo.presentationTimeUs)) {
                            Image img = null;
                            try {
                                img = alphaCodec.getOutputImage(outIdx);
                                if (img != null) {
                                    Image.Plane[] planes = img.getPlanes();
                                    if (planes.length >= 1) {
                                        scratchA = ensurePlaneBytes(planes[0].getBuffer(), scratchA);
                                        byte[] alpha = extractAlphaChannel(img, planes[0], scratchA, outW, outH);
                                        long pts = alphaInfo.presentationTimeUs;
                                        int[] rgb = rgbByPts.remove(pts);
                                        if (rgb != null) {
                                            if (alpha.length == totalPixels) {
                                                for (int p = 0; p < totalPixels; p++) {
                                                    rgb[p] = ((alpha[p] & 0xFF) << 24) | (rgb[p] & 0x00FFFFFF);
                                                }
                                            } else {
                                                for (int p = 0; p < totalPixels; p++) {
                                                    rgb[p] = 0xFF000000 | (rgb[p] & 0x00FFFFFF);
                                                }
                                            }
                                            mergedByPts.put(pts, rgb);
                                        } else {
                                            alphaByPts.put(pts, alpha);
                                        }
                                    }
                                }
                            } finally {
                                if (img != null) img.close();
                            }
                        }
                        alphaCodec.releaseOutputBuffer(outIdx, false);
                        if (firstFrameOnly && !mergedByPts.isEmpty()) {
                            mainOutDone = true;
                            alphaOutDone = true;
                            break;
                        }
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        progressed = true;
                    }
                }

                if (mergedByPts.size() >= keptMeta.size()) {
                    mainOutDone = true;
                    alphaOutDone = true;
                    break;
                }

                if (progressed) {
                    spin = 0;
                } else {
                    spin++;
                    if (outTimeoutUs == 0) {
                        SystemClock.sleep(1);
                    }
                }
            }

            List<DecodedFrame> result = new ArrayList<>(keptMeta.size());
            List<WebmFrame> readyMeta = new ArrayList<>(keptMeta.size());
            List<int[]> readyArgb = new ArrayList<>(keptMeta.size());

            for (int i = 0; i < keptMeta.size(); i++) {
                WebmFrame wf = keptMeta.get(i);
                int[] argb = mergedByPts.remove(wf.decodePtsUs);
                if (argb == null) {
                    argb = rgbByPts.remove(wf.decodePtsUs);
                    if (argb != null) {
                        byte[] alpha = useAlpha ? alphaByPts.remove(wf.decodePtsUs) : null;
                        if (alpha != null && alpha.length == totalPixels) {
                            for (int p = 0; p < totalPixels; p++) {
                                argb[p] = ((alpha[p] & 0xFF) << 24) | (argb[p] & 0x00FFFFFF);
                            }
                        } else {
                            for (int p = 0; p < totalPixels; p++) {
                                argb[p] = 0xFF000000 | (argb[p] & 0x00FFFFFF);
                            }
                        }
                    }
                }
                if (argb != null) {
                    readyMeta.add(wf);
                    readyArgb.add(argb);
                }
            }

            if (readyArgb.isEmpty()) {
                return null;
            }

            long avgDeltaUs = 80_000L;
            if (readyMeta.size() >= 2) {
                long span = readyMeta.get(readyMeta.size() - 1).origPtsUs - readyMeta.get(0).origPtsUs;
                if (span > 0) {
                    avgDeltaUs = Math.max(20_000L, span / (readyMeta.size() - 1));
                }
            }
            for (int i = 0; i < readyMeta.size(); i++) {
                long deltaUs;
                if (i + 1 < readyMeta.size()) {
                    deltaUs = readyMeta.get(i + 1).origPtsUs - readyMeta.get(i).origPtsUs;
                    if (deltaUs <= 0) deltaUs = avgDeltaUs;
                } else {
                    deltaUs = avgDeltaUs;
                }
                int delayCs = (int) Math.max(2L, Math.min(500L, Math.round(deltaUs / 10_000.0)));
                result.add(new DecodedFrame(readyArgb.get(i), delayCs));
            }
            return new DecodedSequence(outW, outH, result);
        } catch (Throwable t) {
            PLog.w(TAG, "MediaCodec 解码 WebM 异常: " + t.getMessage());
            return null;
        } finally {
            safeReleaseCodec(mainCodec);
            safeReleaseCodec(alphaCodec);
        }
    }

    private static MediaCodec createDecoder(String mime, int width, int height) {
        String preferredName = null;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            MediaCodecInfo[] infos = list.getCodecInfos();
            for (MediaCodecInfo info : infos) {
                if (info.isEncoder()) continue;
                String name = info.getName();
                boolean isSw = name.startsWith("c2.android.") || name.startsWith("OMX.google.");
                if (!isSw) continue;
                for (String type : info.getSupportedTypes()) {
                    if (type.equalsIgnoreCase(mime)) {
                        preferredName = name;
                        break;
                    }
                }
                if (preferredName != null) break;
            }
        } catch (Throwable ignored) {}

        MediaCodec codec = tryStartDecoder(preferredName, mime, width, height, true);
        if (codec != null) return codec;
        codec = tryStartDecoder(preferredName, mime, width, height, false);
        if (codec != null) return codec;
        if (preferredName != null) {
            codec = tryStartDecoder(null, mime, width, height, true);
            if (codec != null) return codec;
            return tryStartDecoder(null, mime, width, height, false);
        }
        return null;
    }

    private static MediaCodec tryStartDecoder(String codecName, String mime, int width, int height, boolean setColorFmt) {
        MediaCodec codec = null;
        try {
            MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
            if (setColorFmt) {
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            }
            codec = (codecName != null) ? MediaCodec.createByCodecName(codecName) : MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            return codec;
        } catch (Throwable t) {
            safeReleaseCodec(codec);
            return null;
        }
    }

    private static void safeReleaseCodec(MediaCodec codec) {
        if (codec == null) return;
        try {
            codec.stop();
        } catch (Throwable ignored) {}
        try {
            codec.release();
        } catch (Throwable ignored) {}
    }

    private static byte[] ensurePlaneBytes(ByteBuffer buf, byte[] reuse) {
        buf.rewind();
        int rem = buf.remaining();
        if (reuse == null || reuse.length < rem) {
            reuse = new byte[rem];
        }
        buf.get(reuse, 0, rem);
        return reuse;
    }

    private static int[] convertYuvImageToRgb(
            Image img,
            Image.Plane[] planes,
            byte[] yData,
            byte[] uData,
            byte[] vData,
            int outW,
            int outH
    ) {
        Rect crop = img.getCropRect();
        int imgW = img.getWidth();
        int imgH = img.getHeight();
        int cropL = (crop != null && crop.width() > 0) ? Math.max(0, crop.left) : 0;
        int cropT = (crop != null && crop.height() > 0) ? Math.max(0, crop.top) : 0;
        int cropW = (crop != null && crop.width() > 0) ? Math.min(imgW - cropL, crop.width()) : imgW;
        int cropH = (crop != null && crop.height() > 0) ? Math.min(imgH - cropT, crop.height()) : imgH;

        int yRowStride = planes[0].getRowStride();
        int yPixStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixStride = planes[2].getPixelStride();

        int[] out = new int[outW * outH];
        int yLen = yData.length;
        int uLen = uData.length;
        int vLen = vData.length;

        for (int dy = 0; dy < outH; dy++) {
            int sy = cropT + (dy * cropH) / outH;
            int uvRow = sy >> 1;
            int yRowBase = sy * yRowStride;
            int uRowBase = uvRow * uRowStride;
            int vRowBase = uvRow * vRowStride;
            int dstBase = dy * outW;

            for (int dx = 0; dx < outW; dx++) {
                int sx = cropL + (dx * cropW) / outW;
                int yIdx = yRowBase + sx * yPixStride;
                int uvCol = sx >> 1;
                int uIdx = uRowBase + uvCol * uPixStride;
                int vIdx = vRowBase + uvCol * vPixStride;

                int yVal = (yIdx >= 0 && yIdx < yLen) ? (yData[yIdx] & 0xFF) : 16;
                int uVal = (uIdx >= 0 && uIdx < uLen) ? (uData[uIdx] & 0xFF) : 128;
                int vVal = (vIdx >= 0 && vIdx < vLen) ? (vData[vIdx] & 0xFF) : 128;

                int c = yVal - 16;
                if (c < 0) c = 0;
                int d = uVal - 128;
                int e = vVal - 128;

                int r = (298 * c + 409 * e + 128) >> 8;
                int g = (298 * c - 100 * d - 208 * e + 128) >> 8;
                int b = (298 * c + 516 * d + 128) >> 8;

                if (r < 0) r = 0; else if (r > 255) r = 255;
                if (g < 0) g = 0; else if (g > 255) g = 255;
                if (b < 0) b = 0; else if (b > 255) b = 255;

                out[dstBase + dx] = (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    private static byte[] extractAlphaChannel(
            Image img,
            Image.Plane yPlane,
            byte[] aData,
            int outW,
            int outH
    ) {
        Rect crop = img.getCropRect();
        int imgW = img.getWidth();
        int imgH = img.getHeight();
        int cropL = (crop != null && crop.width() > 0) ? Math.max(0, crop.left) : 0;
        int cropT = (crop != null && crop.height() > 0) ? Math.max(0, crop.top) : 0;
        int cropW = (crop != null && crop.width() > 0) ? Math.min(imgW - cropL, crop.width()) : imgW;
        int cropH = (crop != null && crop.height() > 0) ? Math.min(imgH - cropT, crop.height()) : imgH;

        int rowStride = yPlane.getRowStride();
        int pixStride = yPlane.getPixelStride();
        int len = aData.length;

        byte[] out = new byte[outW * outH];
        for (int dy = 0; dy < outH; dy++) {
            int sy = cropT + (dy * cropH) / outH;
            int rowBase = sy * rowStride;
            int dstBase = dy * outW;
            for (int dx = 0; dx < outW; dx++) {
                int sx = cropL + (dx * cropW) / outW;
                int idx = rowBase + sx * pixStride;
                int raw = (idx >= 0 && idx < len) ? (aData[idx] & 0xFF) : 0;
                int alpha = ((raw - 16) * 255 + 109) / 219;
                if (alpha < 0) alpha = 0;
                else if (alpha > 255) alpha = 255;
                out[dstBase + dx] = (byte) alpha;
            }
        }
        return out;
    }

    private static DecodedSequence decodeViaMetadataRetriever(File webmFile, boolean firstFrameOnly) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(webmFile.getAbsolutePath());
            String durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long durationMs = 0L;
            if (durStr != null) {
                try {
                    durationMs = Long.parseLong(durStr.trim());
                } catch (Throwable ignored) {}
            }
            if (durationMs <= 0) durationMs = 1000L;
            if (durationMs > 5000L) durationMs = 5000L;

            long stepMs = 120L;
            List<DecodedFrame> frames = new ArrayList<>();
            int outW = 0;
            int outH = 0;

            long tMs = 0L;
            long mmrStart = SystemClock.elapsedRealtime();
            int maxFallbackFrames = firstFrameOnly ? 1 : 16;
            for (int i = 0; i < maxFallbackFrames && (i == 0 || tMs < durationMs); i++) {
                if (i > 0 && (SystemClock.elapsedRealtime() - mmrStart) > 2500L) break;
                Bitmap raw = mmr.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                if (raw == null && i == 0) {
                    raw = mmr.getFrameAtTime(0L);
                }
                if (raw != null) {
                    if (outW == 0) {
                        int rw = raw.getWidth();
                        int rh = raw.getHeight();
                        int maxD = Math.max(rw, rh);
                        if (maxD > MAX_OUTPUT_DIM) {
                            float scale = MAX_OUTPUT_DIM / (float) maxD;
                            outW = Math.max(1, Math.round(rw * scale));
                            outH = Math.max(1, Math.round(rh * scale));
                        } else {
                            outW = rw;
                            outH = rh;
                        }
                    }
                    Bitmap scaled = (raw.getWidth() == outW && raw.getHeight() == outH)
                            ? raw
                            : Bitmap.createScaledBitmap(raw, outW, outH, true);
                    int[] px = new int[outW * outH];
                    scaled.getPixels(px, 0, outW, 0, 0, outW, outH);
                    frames.add(new DecodedFrame(px, (int) (stepMs / 10L)));
                    if (scaled != raw) scaled.recycle();
                    raw.recycle();
                }
                tMs += stepMs;
            }
            return frames.isEmpty() ? null : new DecodedSequence(outW, outH, frames);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {}
        }
    }

    private static byte[] readAllBytes(File file) throws IOException {
        int len = (int) file.length();
        byte[] data = new byte[len];
        try (FileInputStream fis = new FileInputStream(file)) {
            int off = 0;
            while (off < len) {
                int r = fis.read(data, off, len - off);
                if (r < 0) break;
                off += r;
            }
            return (off == len) ? data : Arrays.copyOf(data, off);
        }
    }

    // ==================== 轻量 WebM EBML 解析器 ====================

    private static final class WebmParser {

        private static final int ID_EBML = 0x1A45DFA3;
        private static final int ID_SEGMENT = 0x18538067;
        private static final int ID_INFO = 0x1549A966;
        private static final int ID_TIMECODE_SCALE = 0x2AD7B1;
        private static final int ID_TRACKS = 0x1654AE6B;
        private static final int ID_TRACK_ENTRY = 0xAE;
        private static final int ID_TRACK_NUMBER = 0xD7;
        private static final int ID_TRACK_TYPE = 0x83;
        private static final int ID_CODEC_ID = 0x86;
        private static final int ID_VIDEO = 0xE0;
        private static final int ID_PIXEL_WIDTH = 0xB0;
        private static final int ID_PIXEL_HEIGHT = 0xBA;
        private static final int ID_ALPHA_MODE = 0x53C0;
        private static final int ID_CLUSTER = 0x1F43B675;
        private static final int ID_TIMESTAMP = 0xE7;
        private static final int ID_SIMPLE_BLOCK = 0xA3;
        private static final int ID_BLOCK_GROUP = 0xA0;
        private static final int ID_BLOCK = 0xA1;
        private static final int ID_BLOCK_ADDITIONS = 0x75A1;
        private static final int ID_BLOCK_MORE = 0xA6;
        private static final int ID_BLOCK_ADD_ID = 0xEE;
        private static final int ID_BLOCK_ADDITIONAL = 0xA5;

        static WebmTrack parse(byte[] data) {
            if (data == null || data.length < 16) return null;
            WebmTrack track = new WebmTrack();
            int[] pos = new int[]{0};
            boolean[] unknown = new boolean[1];

            while (pos[0] < data.length) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, unknown);
                if (size < 0) break;

                int start = pos[0];
                int end = unknown[0] ? data.length : safeEnd(start, size, data.length);

                if (id == ID_SEGMENT) {
                    parseSegment(data, start, end, track);
                    break;
                } else if (id == ID_EBML || id > 0) {
                    pos[0] = end;
                } else {
                    break;
                }
            }
            return track;
        }

        private static void parseSegment(byte[] data, int start, int end, WebmTrack track) {
            int[] pos = new int[]{start};
            boolean[] unknown = new boolean[1];
            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, unknown);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = unknown[0] ? end : safeEnd(childStart, size, end);

                if (id == ID_INFO) {
                    parseInfo(data, childStart, childEnd, track);
                } else if (id == ID_TRACKS) {
                    parseTracks(data, childStart, childEnd, track);
                } else if (id == ID_CLUSTER) {
                    childEnd = parseCluster(data, childStart, childEnd, track);
                }
                pos[0] = childEnd;
            }
        }

        private static void parseInfo(byte[] data, int start, int end, WebmTrack track) {
            int[] pos = new int[]{start};
            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, null);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = safeEnd(childStart, size, end);
                if (id == ID_TIMECODE_SCALE) {
                    long scale = readUint(data, childStart, childEnd);
                    if (scale > 0) track.timecodeScaleNs = scale;
                }
                pos[0] = childEnd;
            }
        }

        private static void parseTracks(byte[] data, int start, int end, WebmTrack track) {
            int[] pos = new int[]{start};
            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, null);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = safeEnd(childStart, size, end);
                if (id == ID_TRACK_ENTRY) {
                    parseTrackEntry(data, childStart, childEnd, track);
                }
                pos[0] = childEnd;
            }
        }

        private static void parseTrackEntry(byte[] data, int start, int end, WebmTrack outTrack) {
            int[] pos = new int[]{start};
            int trackNum = -1;
            int trackType = -1;
            String codecId = null;
            int w = 0;
            int h = 0;
            boolean hasAlpha = false;

            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, null);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = safeEnd(childStart, size, end);

                if (id == ID_TRACK_NUMBER) {
                    trackNum = (int) readUint(data, childStart, childEnd);
                } else if (id == ID_TRACK_TYPE) {
                    trackType = (int) readUint(data, childStart, childEnd);
                } else if (id == ID_CODEC_ID) {
                    codecId = new String(data, childStart, childEnd - childStart, StandardCharsets.US_ASCII);
                } else if (id == ID_VIDEO) {
                    int[] vPos = new int[]{childStart};
                    while (vPos[0] < childEnd) {
                        int vid = readId(data, vPos);
                        if (vid < 0) break;
                        long vsize = readSize(data, vPos, null);
                        if (vsize < 0) break;
                        int vs = vPos[0];
                        int ve = safeEnd(vs, vsize, childEnd);
                        if (vid == ID_PIXEL_WIDTH) {
                            w = (int) readUint(data, vs, ve);
                        } else if (vid == ID_PIXEL_HEIGHT) {
                            h = (int) readUint(data, vs, ve);
                        } else if (vid == ID_ALPHA_MODE) {
                            if (readUint(data, vs, ve) == 1L) hasAlpha = true;
                        }
                        vPos[0] = ve;
                    }
                }
                pos[0] = childEnd;
            }

            if (trackType == 1 && outTrack.videoTrackNumber == -1) {
                outTrack.videoTrackNumber = trackNum > 0 ? trackNum : 1;
                outTrack.width = w;
                outTrack.height = h;
                outTrack.hasAlpha = hasAlpha;
                if (codecId != null && codecId.startsWith("V_VP8")) {
                    outTrack.mime = "video/x-vnd.on2.vp8";
                } else if (codecId != null && codecId.startsWith("V_AV1")) {
                    outTrack.mime = "video/av01";
                } else {
                    outTrack.mime = "video/x-vnd.on2.vp9";
                }
            }
        }

        private static int parseCluster(byte[] data, int start, int end, WebmTrack track) {
            int[] pos = new int[]{start};
            boolean[] unknown = new boolean[1];
            long clusterTimecode = 0L;

            while (pos[0] < end) {
                int elemStart = pos[0];
                int id = readId(data, pos);
                if (id < 0) break;
                if (id == ID_CLUSTER) {
                    return elemStart;
                }
                long size = readSize(data, pos, unknown);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = unknown[0] ? end : safeEnd(childStart, size, end);

                if (id == ID_TIMESTAMP) {
                    clusterTimecode = readUint(data, childStart, childEnd);
                } else if (id == ID_SIMPLE_BLOCK) {
                    WebmFrame wf = parseBlock(data, childStart, childEnd, clusterTimecode, track);
                    if (wf != null) {
                        track.frames.add(wf);
                    }
                } else if (id == ID_BLOCK_GROUP) {
                    parseBlockGroup(data, childStart, childEnd, clusterTimecode, track);
                }
                pos[0] = childEnd;
            }
            return end;
        }

        private static void parseBlockGroup(byte[] data, int start, int end, long clusterTimecode, WebmTrack track) {
            int[] pos = new int[]{start};
            WebmFrame frame = null;
            byte[] alpha = null;

            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, null);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = safeEnd(childStart, size, end);

                if (id == ID_BLOCK) {
                    frame = parseBlock(data, childStart, childEnd, clusterTimecode, track);
                } else if (id == ID_BLOCK_ADDITIONS) {
                    alpha = parseBlockAdditions(data, childStart, childEnd);
                }
                pos[0] = childEnd;
            }

            if (frame != null) {
                if (alpha != null && alpha.length > 0) {
                    frame.alphaData = alpha;
                    track.hasAlpha = true;
                }
                track.frames.add(frame);
            }
        }

        private static byte[] parseBlockAdditions(byte[] data, int start, int end) {
            int[] pos = new int[]{start};
            while (pos[0] < end) {
                int id = readId(data, pos);
                if (id < 0) break;
                long size = readSize(data, pos, null);
                if (size < 0) break;
                int childStart = pos[0];
                int childEnd = safeEnd(childStart, size, end);
                if (id == ID_BLOCK_MORE) {
                    long addId = 1L;
                    byte[] additional = null;
                    int[] mPos = new int[]{childStart};
                    while (mPos[0] < childEnd) {
                        int mid = readId(data, mPos);
                        if (mid < 0) break;
                        long msize = readSize(data, mPos, null);
                        if (msize < 0) break;
                        int ms = mPos[0];
                        int me = safeEnd(ms, msize, childEnd);
                        if (mid == ID_BLOCK_ADD_ID) {
                            addId = readUint(data, ms, me);
                        } else if (mid == ID_BLOCK_ADDITIONAL) {
                            additional = Arrays.copyOfRange(data, ms, me);
                        }
                        mPos[0] = me;
                    }
                    if (addId == 1L && additional != null && additional.length > 0) {
                        return additional;
                    }
                }
                pos[0] = childEnd;
            }
            return null;
        }

        private static WebmFrame parseBlock(byte[] data, int start, int end, long clusterTimecode, WebmTrack track) {
            if (start >= end) return null;
            int[] pos = new int[]{start};
            long trackNum = readSize(data, pos, null);
            int targetTrack = track.videoTrackNumber > 0 ? track.videoTrackNumber : 1;
            if (trackNum != targetTrack) {
                return null;
            }
            int p = pos[0];
            if (p + 3 > end) return null;

            short relTime = (short) (((data[p] & 0xFF) << 8) | (data[p + 1] & 0xFF));
            int flags = data[p + 2] & 0xFF;
            int payloadStart = p + 3;
            if ((flags & 0x06) != 0) {
                return null;
            }
            if (payloadStart >= end) return null;

            WebmFrame wf = new WebmFrame();
            long rawTs = clusterTimecode + relTime;
            wf.origPtsUs = Math.max(0L, (rawTs * track.timecodeScaleNs) / 1000L);
            wf.mainData = Arrays.copyOfRange(data, payloadStart, end);
            return wf;
        }

        private static int readId(byte[] data, int[] posRef) {
            int pos = posRef[0];
            if (pos < 0 || pos >= data.length) return -1;
            int b0 = data[pos] & 0xFF;
            if (b0 == 0) return -1;
            int mask = 0x80;
            int len = 1;
            while (len <= 4 && (b0 & mask) == 0) {
                mask >>= 1;
                len++;
            }
            if (len > 4 || pos + len > data.length) return -1;
            int id = 0;
            for (int i = 0; i < len; i++) {
                id = (id << 8) | (data[pos + i] & 0xFF);
            }
            posRef[0] = pos + len;
            return id;
        }

        private static long readSize(byte[] data, int[] posRef, boolean[] isUnknownOut) {
            int pos = posRef[0];
            if (pos < 0 || pos >= data.length) return -1;
            int b0 = data[pos] & 0xFF;
            if (b0 == 0) return -1;
            int mask = 0x80;
            int len = 1;
            while (len <= 8 && (b0 & mask) == 0) {
                mask >>= 1;
                len++;
            }
            if (len > 8 || pos + len > data.length) return -1;
            long val = b0 & (mask - 1);
            for (int i = 1; i < len; i++) {
                val = (val << 8) | (data[pos + i] & 0xFFL);
            }
            posRef[0] = pos + len;
            if (isUnknownOut != null) {
                long allOnes = (1L << (7 * len)) - 1L;
                isUnknownOut[0] = (val == allOnes);
            }
            return val;
        }

        private static long readUint(byte[] data, int start, int end) {
            long val = 0L;
            int count = Math.min(8, Math.max(0, end - start));
            for (int i = 0; i < count; i++) {
                val = (val << 8) | (data[start + i] & 0xFFL);
            }
            return val;
        }

        private static int safeEnd(int start, long size, int limit) {
            if (size <= 0) return start;
            long end = start + size;
            if (end < start || end > limit) return limit;
            return (int) end;
        }
    }

    // ==================== 透明 GIF89a 编码 (Octree + 标准 LZW) ====================

    private static final int[] BAYER_4X4 = {
        -7,  1, -5,  3,
         5, -3,  7, -1,
        -4,  4, -6,  2,
         8,  0,  6, -2
    };

    private static void encodeTransparentGif(DecodedSequence seq, OutputStream out) throws IOException {
        int w = seq.width;
        int h = seq.height;

        OctreeQuantizer quantizer = new OctreeQuantizer();
        for (int i = 0; i < seq.frames.size(); i++) {
            int[] px = seq.frames.get(i).argb;
            int step = Math.max(1, px.length / 4096);
            for (int p = 0; p < px.length; p += step) {
                int argb = px[p];
                if (((argb >>> 24) & 0xFF) >= ALPHA_THRESHOLD) {
                    quantizer.addColor((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF);
                }
            }
        }

        int[] palette = quantizer.buildPalette(255);
        int paletteCount = quantizer.getColorCount();
        int[] lut = new int[32768];
        boolean useDither = paletteCount > 64;

        out.write('G'); out.write('I'); out.write('F');
        out.write('8'); out.write('9'); out.write('a');
        writeShortLE(out, w);
        writeShortLE(out, h);
        out.write(0xF7);
        out.write(0x00);
        out.write(0x00);

        for (int i = 0; i < 256; i++) {
            int rgb = (i < paletteCount) ? palette[i] : 0;
            out.write((rgb >> 16) & 0xFF);
            out.write((rgb >> 8) & 0xFF);
            out.write(rgb & 0xFF);
        }

        out.write(0x21);
        out.write(0xFF);
        out.write(11);
        out.write("NETSCAPE2.0".getBytes(StandardCharsets.US_ASCII));
        out.write(3);
        out.write(1);
        writeShortLE(out, 0);
        out.write(0);

        byte[] indices = new byte[w * h];
        LzwEncoder lzw = new LzwEncoder();

        for (int f = 0; f < seq.frames.size(); f++) {
            DecodedFrame frame = seq.frames.get(f);
            int[] px = frame.argb;

            for (int y = 0; y < h; y++) {
                int rowOff = y * w;
                int bayerRow = (y & 3) << 2;
                for (int x = 0; x < w; x++) {
                    int argb = px[rowOff + x];
                    int a = (argb >>> 24) & 0xFF;
                    if (a < ALPHA_THRESHOLD) {
                        indices[rowOff + x] = 0;
                        continue;
                    }
                    int r = (argb >> 16) & 0xFF;
                    int g = (argb >> 8) & 0xFF;
                    int b = argb & 0xFF;

                    if (useDither) {
                        int d = BAYER_4X4[bayerRow | (x & 3)];
                        r += d; g += d; b += d;
                        if (r < 0) r = 0; else if (r > 255) r = 255;
                        if (g < 0) g = 0; else if (g > 255) g = 255;
                        if (b < 0) b = 0; else if (b > 255) b = 255;
                    }

                    int key = ((r & 0xF8) << 7) | ((g & 0xF8) << 2) | (b >> 3);
                    int idx = lut[key];
                    if (idx == 0) {
                        idx = findNearestColorIndex(palette, paletteCount,
                                (r & 0xF8) | 4, (g & 0xF8) | 4, (b & 0xF8) | 4);
                        lut[key] = idx;
                    }
                    indices[rowOff + x] = (byte) idx;
                }
            }

            out.write(0x21);
            out.write(0xF9);
            out.write(4);
            out.write(0x09);
            writeShortLE(out, frame.delayCs);
            out.write(0);
            out.write(0);

            out.write(0x2C);
            writeShortLE(out, 0);
            writeShortLE(out, 0);
            writeShortLE(out, w);
            writeShortLE(out, h);
            out.write(0x00);

            lzw.encode(indices, out);
        }

        out.write(0x3B);
    }

    private static int findNearestColorIndex(int[] palette, int count, int r, int g, int b) {
        if (count <= 1) return 1;
        int bestIdx = 1;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 1; i < count; i++) {
            int pr = (palette[i] >> 16) & 0xFF;
            int pg = (palette[i] >> 8) & 0xFF;
            int pb = palette[i] & 0xFF;
            int dr = r - pr;
            int dg = g - pg;
            int db = b - pb;
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
                if (dist == 0) break;
            }
        }
        return bestIdx;
    }

    private static void writeShortLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static final class OctreeQuantizer {
        private static final class Node {
            boolean isLeaf;
            long pixelCount;
            long rSum, gSum, bSum;
            Node[] children = new Node[8];
            Node nextReducible;
        }

        private final Node root = new Node();
        private final Node[] reducible = new Node[8];
        private int leafCount = 0;
        private int finalCount = 2;

        void addColor(int r, int g, int b) {
            Node cur = root;
            for (int level = 0; level < 8; level++) {
                int shift = 7 - level;
                int idx = (((r >> shift) & 1) << 2)
                        | (((g >> shift) & 1) << 1)
                        | ((b >> shift) & 1);
                Node child = cur.children[idx];
                if (child == null) {
                    child = new Node();
                    cur.children[idx] = child;
                    if (level == 7) {
                        child.isLeaf = true;
                        leafCount++;
                    } else {
                        child.nextReducible = reducible[level];
                        reducible[level] = child;
                    }
                }
                cur = child;
                if (cur.isLeaf) {
                    cur.pixelCount++;
                    cur.rSum += r;
                    cur.gSum += g;
                    cur.bSum += b;
                    return;
                }
            }
        }

        int[] buildPalette(int maxColors) {
            while (leafCount > maxColors) {
                reduceOne();
            }
            int[] palette = new int[256];
            palette[0] = 0x00000000;
            int[] idxRef = new int[]{1};
            collectPalette(root, palette, idxRef, maxColors);
            if (idxRef[0] == 1) {
                palette[1] = 0x00000000;
                idxRef[0] = 2;
            }
            finalCount = idxRef[0];
            return palette;
        }

        int getColorCount() {
            return finalCount;
        }

        private void reduceOne() {
            int level = 6;
            while (level >= 0 && reducible[level] == null) {
                level--;
            }
            if (level < 0) return;

            Node node = reducible[level];
            reducible[level] = node.nextReducible;

            long r = 0, g = 0, b = 0, count = 0;
            int childrenCount = 0;
            for (int i = 0; i < 8; i++) {
                Node ch = node.children[i];
                if (ch != null) {
                    r += ch.rSum;
                    g += ch.gSum;
                    b += ch.bSum;
                    count += ch.pixelCount;
                    node.children[i] = null;
                    childrenCount++;
                }
            }
            node.isLeaf = true;
            node.rSum = r;
            node.gSum = g;
            node.bSum = b;
            node.pixelCount = count;
            leafCount -= (childrenCount - 1);
        }

        private void collectPalette(Node node, int[] palette, int[] idxRef, int maxColors) {
            if (node == null || idxRef[0] > maxColors) return;
            if (node.isLeaf) {
                if (node.pixelCount > 0) {
                    int r = (int) (node.rSum / node.pixelCount);
                    int g = (int) (node.gSum / node.pixelCount);
                    int b = (int) (node.bSum / node.pixelCount);
                    palette[idxRef[0]++] = (r << 16) | (g << 8) | b;
                }
                return;
            }
            for (int i = 0; i < 8; i++) {
                if (node.children[i] != null) {
                    collectPalette(node.children[i], palette, idxRef, maxColors);
                }
            }
        }
    }

    private static final class LzwEncoder {
        private static final int HSIZE = 5003;
        private static final int MAX_BITS = 12;
        private static final int MAX_MAXCODE = 1 << MAX_BITS;
        private static final int INIT_CODE_SIZE = 8;
        private static final int CLEAR_CODE = 1 << INIT_CODE_SIZE;
        private static final int EOF_CODE = CLEAR_CODE + 1;

        private static final int[] MASKS = {
            0x0000, 0x0001, 0x0003, 0x0007, 0x000F,
            0x001F, 0x003F, 0x007F, 0x00FF, 0x01FF,
            0x03FF, 0x07FF, 0x0FFF, 0x1FFF, 0x3FFF,
            0x7FFF, 0xFFFF
        };

        private final int[] htab = new int[HSIZE];
        private final int[] codetab = new int[HSIZE];
        private final byte[] accum = new byte[256];

        private int nBits;
        private int maxCode;
        private int freeEnt;
        private boolean clearFlg;
        private int curAccum;
        private int curBits;
        private int aCount;

        void encode(byte[] pixels, OutputStream out) throws IOException {
            out.write(INIT_CODE_SIZE);
            curAccum = 0;
            curBits = 0;
            aCount = 0;
            clearFlg = false;

            nBits = INIT_CODE_SIZE + 1;
            maxCode = (1 << nBits) - 1;
            freeEnt = EOF_CODE + 1;
            clearHash();

            output(CLEAR_CODE, out);

            int ent = pixels[0] & 0xFF;
            for (int i = 1; i < pixels.length; i++) {
                int c = pixels[i] & 0xFF;
                int fcode = (c << MAX_BITS) + ent;
                int h = (c << 4) ^ ent;

                if (htab[h] == fcode) {
                    ent = codetab[h];
                    continue;
                }
                if (htab[h] >= 0) {
                    int disp = (h == 0) ? 1 : HSIZE - h;
                    boolean found = false;
                    while (true) {
                        h -= disp;
                        if (h < 0) h += HSIZE;
                        if (htab[h] == fcode) {
                            ent = codetab[h];
                            found = true;
                            break;
                        }
                        if (htab[h] < 0) break;
                    }
                    if (found) continue;
                }

                output(ent, out);
                ent = c;

                if (freeEnt < MAX_MAXCODE) {
                    codetab[h] = freeEnt++;
                    htab[h] = fcode;
                } else {
                    clearHash();
                    freeEnt = EOF_CODE + 1;
                    clearFlg = true;
                    output(CLEAR_CODE, out);
                }
            }

            output(ent, out);
            output(EOF_CODE, out);
            out.write(0);
        }

        private void clearHash() {
            Arrays.fill(htab, -1);
        }

        private void output(int code, OutputStream out) throws IOException {
            curAccum &= MASKS[curBits];
            if (curBits > 0) {
                curAccum |= (code << curBits);
            } else {
                curAccum = code;
            }
            curBits += nBits;

            while (curBits >= 8) {
                charOut((byte) (curAccum & 0xFF), out);
                curAccum >>= 8;
                curBits -= 8;
            }

            if (freeEnt > maxCode || clearFlg) {
                if (clearFlg) {
                    nBits = INIT_CODE_SIZE + 1;
                    maxCode = (1 << nBits) - 1;
                    clearFlg = false;
                } else {
                    nBits++;
                    if (nBits == MAX_BITS) {
                        maxCode = MAX_MAXCODE;
                    } else {
                        maxCode = (1 << nBits) - 1;
                    }
                }
            }

            if (code == EOF_CODE) {
                while (curBits > 0) {
                    charOut((byte) (curAccum & 0xFF), out);
                    curAccum >>= 8;
                    curBits -= 8;
                }
                curBits = 0;
                curAccum = 0;
                flushPacket(out);
            }
        }

        private void flushPacket(OutputStream out) throws IOException {
            if (aCount > 0) {
                out.write(aCount);
                out.write(accum, 0, aCount);
                aCount = 0;
            }
        }

        private void charOut(byte c, OutputStream out) throws IOException {
            accum[aCount++] = c;
            if (aCount >= 254) {
                flushPacket(out);
            }
        }
    }
}
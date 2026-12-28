package com.dsh.rec;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;

/** 无损裁剪与拼接：只搬码流，不重新编码。 */
public class MediaClipper {

    public static void trim(File in, File out, long startUs, long endUs) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(in.getAbsolutePath());
        MediaMuxer mx = new MediaMuxer(out.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int n = ex.getTrackCount();
        int[] map = new int[n];
        for (int i = 0; i < n; i++) {
            MediaFormat fmt = ex.getTrackFormat(i);
            for (String k : new String[]{"csd-0", "csd-1", "csd-2"}) {
                if (!fmt.containsKey(k)) continue;
                java.nio.ByteBuffer b = fmt.getByteBuffer(k);
                if (b != null) b.position(0);
            }
            int mimeLen = fmt.containsKey(MediaFormat.KEY_MIME) ? 1 : 0;
            android.util.Log.d("DSHRec", "track " + i + " mime=" + fmt.getString(MediaFormat.KEY_MIME)
                    + " hasMime=" + mimeLen
                    + " csd0=" + (fmt.containsKey("csd-0") ? fmt.getByteBuffer("csd-0").remaining() : -1));
            map[i] = mx.addTrack(fmt);
            android.util.Log.d("DSHRec", "addTrack[" + i + "] -> " + map[i]);
            if (map[i] < 0) throw new IllegalStateException("addTrack failed for track " + i);
        }
        for (int i = 0; i < n; i++) ex.selectTrack(i);
        mx.start();
        ByteBuffer buf = ByteBuffer.allocate(2 << 20);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        long base = -1;
        while (true) {
            int size = ex.readSampleData(buf, 0);
            if (size < 0) break;
            long pts = ex.getSampleTime();
            if (pts > endUs) break;
            int track = ex.getSampleTrackIndex();
            if (track < 0) break;
            if (base < 0) base = pts;
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = pts - base;
            info.flags = ex.getSampleFlags();
            mx.writeSampleData(map[track], buf, info);
            ex.advance();
        }
        try { mx.stop(); } catch (Exception ignored) {}
        mx.release();
        ex.release();
    }

    static MediaFormat rebuild(MediaFormat src) {
        String mime = src.getString(MediaFormat.KEY_MIME);
        MediaFormat f;
        if (mime != null && mime.startsWith("video/")) {
            f = MediaFormat.createVideoFormat(mime,
                    src.getInteger(MediaFormat.KEY_WIDTH),
                    src.getInteger(MediaFormat.KEY_HEIGHT));
            for (String k : new String[]{"csd-0", "csd-1", "csd-2"}) {
                if (src.containsKey(k)) {
                    java.nio.ByteBuffer b = src.getByteBuffer(k);
                    if (b != null) { b.position(0); f.setByteBuffer(k, b); }
                }
            }
            if (src.containsKey(MediaFormat.KEY_ROTATION))
                f.setInteger(MediaFormat.KEY_ROTATION, src.getInteger(MediaFormat.KEY_ROTATION));
        } else {
            f = MediaFormat.createAudioFormat(mime,
                    src.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    src.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
            if (src.containsKey("csd-0")) {
                java.nio.ByteBuffer b = src.getByteBuffer("csd-0");
                if (b != null) { b.position(0); f.setByteBuffer("csd-0", b); }
            }
        }
        android.util.Log.d("DSHRec", "rebuild mime=" + mime);
        return f;
    }

    static void fixCsd(MediaFormat f) {
        String[] keys = {"csd-0", "csd-1", "csd-2"};
        for (String k : keys) {
            if (!f.containsKey(k)) continue;
            java.nio.ByteBuffer b = f.getByteBuffer(k);
            if (b != null) { b.position(0); b.limit(b.capacity()); }
        }
    }

    public static void concat(List<File> ins, File out) throws Exception {
        MediaMuxer mx = new MediaMuxer(out.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        MediaExtractor first = new MediaExtractor();
        first.setDataSource(ins.get(0).getAbsolutePath());
        int tracks = first.getTrackCount();
        int[] map = new int[tracks];
        for (int i = 0; i < tracks; i++) {
            first.selectTrack(i);
            MediaFormat ff = first.getTrackFormat(i);
            fixCsd(ff);
            map[i] = mx.addTrack(rebuild(ff));
        }
        first.release();
        mx.start();

        ByteBuffer buf = ByteBuffer.allocate(2 << 20);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long offset = 0;
        for (File f : ins) {
            MediaExtractor ex = new MediaExtractor();
            ex.setDataSource(f.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount() && i < tracks; i++) ex.selectTrack(i);
            long last = 0, base = -1;
            while (true) {
                int size = ex.readSampleData(buf, 0);
                if (size < 0) break;
                long pts = ex.getSampleTime();
                int track = ex.getSampleTrackIndex();
                if (track < 0) break;
                if (base < 0) base = pts;
                if (track >= tracks) { ex.advance(); continue; }
                long adj = pts - base;
                if (adj < 0) adj = 0;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = offset + adj;
                info.flags = ex.getSampleFlags();
                mx.writeSampleData(map[track], buf, info);
                if (adj > last) last = adj;
                ex.advance();
            }
            offset += last + 40000;
            ex.release();
        }
        try { mx.stop(); } catch (Exception ignored) {}
        mx.release();
    }
}

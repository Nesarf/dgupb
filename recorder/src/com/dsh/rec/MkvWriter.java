package com.dsh.rec;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** 极简 Matroska (MKV) 封装器：只写 SimpleBlock，容器长度用未知值。 */
public class MkvWriter implements Closeable {

    static final int ID_EBML = 0x1A45DFA3, ID_EBML_VERSION = 0x4286, ID_EBML_READ_VERSION = 0x42F7;
    static final int ID_MAX_ID_LENGTH = 0x42F2, ID_MAX_SIZE_LENGTH = 0x42F3;
    static final int ID_DOC_TYPE = 0x4282, ID_DOC_TYPE_VERSION = 0x4287, ID_DOC_TYPE_READ_VERSION = 0x4285;
    static final int ID_SEGMENT = 0x18538067, ID_INFO = 0x1549A966, ID_TIMECODE_SCALE = 0x2AD7B1;
    static final int ID_MUXING_APP = 0x4D80, ID_WRITING_APP = 0x5741;
    static final int ID_TRACKS = 0x1654AE6B, ID_TRACK_ENTRY = 0xAE, ID_TRACK_NUMBER = 0xD7;
    static final int ID_TRACK_UID = 0x73C5, ID_TRACK_TYPE = 0x83, ID_CODEC_ID = 0x86;
    static final int ID_CODEC_PRIVATE = 0x63A2, ID_VIDEO = 0xE0, ID_PIXEL_WIDTH = 0xB0;
    static final int ID_PIXEL_HEIGHT = 0xBA, ID_AUDIO = 0xE1, ID_SAMPLING_FREQ = 0xB5;
    static final int ID_CHANNELS = 0x9F, ID_BIT_DEPTH = 0x6264;
    static final int ID_CLUSTER = 0x1F43B675, ID_TIMECODE = 0xE7, ID_SIMPLE_BLOCK = 0xA3;

    private final OutputStream out;
    private ByteArrayOutputStream cluster = new ByteArrayOutputStream();
    private long clusterTc = -1;
    private boolean closed = false;

    public static class Track {
        int number, type;
        String codecId;
        byte[] privateData;
        int width, height, sampleRate, channels;
    }

    public MkvWriter(File f, Track video, Track audio) throws IOException {
        out = new FileOutputStream(f);
        writeEbmlHeader();
        writeId(out, ID_SEGMENT);
        out.write(new byte[]{0x01,(byte)0xFF,(byte)0xFF,(byte)0xFF,(byte)0xFF,(byte)0xFF,(byte)0xFF,(byte)0xFF});
        writeInfo();
        writeTracks(video, audio);
    }

    private void writeEbmlHeader() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        elem(b, ID_EBML_VERSION, uint(1));
        elem(b, ID_EBML_READ_VERSION, uint(1));
        elem(b, ID_MAX_ID_LENGTH, uint(4));
        elem(b, ID_MAX_SIZE_LENGTH, uint(8));
        elem(b, ID_DOC_TYPE, str("matroska"));
        elem(b, ID_DOC_TYPE_VERSION, uint(4));
        elem(b, ID_DOC_TYPE_READ_VERSION, uint(2));
        elem(out, ID_EBML, b.toByteArray());
    }

    private void writeInfo() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        elem(b, ID_TIMECODE_SCALE, uint(1000000));
        elem(b, ID_MUXING_APP, str("DSH Rec"));
        elem(b, ID_WRITING_APP, str("DSH Rec"));
        elem(out, ID_INFO, b.toByteArray());
    }

    private void writeTracks(Track video, Track audio) throws IOException {
        ByteArrayOutputStream tracks = new ByteArrayOutputStream();
        if (video != null) tracks.write(trackEntry(video));
        if (audio != null) tracks.write(trackEntry(audio));
        elem(out, ID_TRACKS, tracks.toByteArray());
    }

    private byte[] trackEntry(Track t) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        elem(b, ID_TRACK_NUMBER, uint(t.number));
        elem(b, ID_TRACK_UID, uint(t.number));
        elem(b, ID_TRACK_TYPE, uint(t.type));
        elem(b, ID_CODEC_ID, str(t.codecId));
        if (t.privateData != null && t.privateData.length > 0)
            elem(b, ID_CODEC_PRIVATE, t.privateData);
        if (t.type == 1) {
            ByteArrayOutputStream v = new ByteArrayOutputStream();
            elem(v, ID_PIXEL_WIDTH, uint(t.width));
            elem(v, ID_PIXEL_HEIGHT, uint(t.height));
            elem(b, ID_VIDEO, v.toByteArray());
        } else if (t.type == 2) {
            ByteArrayOutputStream a = new ByteArrayOutputStream();
            elemF(a, ID_SAMPLING_FREQ, t.sampleRate);
            elem(a, ID_CHANNELS, uint(t.channels));
            elem(a, ID_BIT_DEPTH, uint(16));
            elem(b, ID_AUDIO, a.toByteArray());
        }
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        elem(e, ID_TRACK_ENTRY, b.toByteArray());
        return e.toByteArray();
    }

    public synchronized void writeSample(int track, long ptsUs, byte[] data, int off, int len, boolean key)
            throws IOException {
        long ms = ptsUs / 1000;
        if (clusterTc < 0) clusterTc = ms;
        long rel = ms - clusterTc;
        if (rel > 1000 || rel < -30000) {
            flushCluster();
            clusterTc = ms;
            rel = 0;
        }
        ByteArrayOutputStream blk = new ByteArrayOutputStream();
        blk.write(0x80 | (track & 0x7F));
        blk.write((int) ((rel >> 8) & 0xFF));
        blk.write((int) (rel & 0xFF));
        blk.write(key ? 0x80 : 0x00);
        blk.write(data, off, len);
        elem(cluster, ID_SIMPLE_BLOCK, blk.toByteArray());
    }

    private void flushCluster() throws IOException {
        if (cluster.size() == 0) return;
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        elem(c, ID_TIMECODE, uint(clusterTc));
        c.write(cluster.toByteArray());
        elem(out, ID_CLUSTER, c.toByteArray());
        cluster.reset();
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        flushCluster();
        out.flush();
        out.close();
    }

    static byte[] uint(long v) {
        int n = 1;
        if (v > 0xFFFFFF) n = 4; else if (v > 0xFFFF) n = 3; else if (v > 0xFF) n = 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[n - 1 - i] = (byte) ((v >> (8 * i)) & 0xFF);
        return b;
    }

    static byte[] str(String s) {
        try { return s.getBytes("UTF-8"); } catch (Exception e) { return s.getBytes(); }
    }

    static void writeId(OutputStream o, int id) throws IOException {
        if (id > 0xFFFFFF) { o.write((id>>24)&0xFF); o.write((id>>16)&0xFF); o.write((id>>8)&0xFF); o.write(id&0xFF); }
        else if (id > 0xFFFF) { o.write((id>>16)&0xFF); o.write((id>>8)&0xFF); o.write(id&0xFF); }
        else if (id > 0xFF) { o.write((id>>8)&0xFF); o.write(id&0xFF); }
        else o.write(id & 0xFF);
    }

    static void writeSize(OutputStream o, long v) throws IOException {
        o.write(0x01);
        for (int i = 48; i >= 0; i -= 8) o.write((int) ((v >> i) & 0xFF));
    }

    static void elem(OutputStream o, int id, byte[] payload) throws IOException {
        writeId(o, id);
        writeSize(o, payload.length);
        o.write(payload);
    }

    static void elemF(OutputStream o, int id, double v) throws IOException {
        long bits = Double.doubleToLongBits(v);
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) b[i] = (byte) ((bits >> (56 - 8 * i)) & 0xFF);
        elem(o, id, b);
    }
}

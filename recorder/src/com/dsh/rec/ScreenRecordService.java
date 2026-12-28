package com.dsh.rec;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.graphics.Typeface;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

public class ScreenRecordService extends Service {
    public static volatile boolean RUNNING = false;
    static volatile MediaProjection cachedProjection = null;
    static volatile boolean cachedValid = false;
    static final String CH = "rec";
    static final int NID = 42;
    static final int SR = 48000;

    MediaProjection projection;
    VirtualDisplay vdisplay;
    MediaCodec vcodec, acodec;
    Surface vsurface;
    AudioRecord arecord, micRec;
    byte[] micBuf;
    MediaMuxer muxer;
    MkvWriter mkv;
    MediaFormat mkvVFmt, mkvAFmt;
    boolean mkvMode = false, mkvStarted = false;
    File tmpFile, wavFile;
    boolean hasAudio = true, usePcm = false;
    String afFmt = "0";
    RandomAccessFile wavRaf;
    long pcmBytes = 0;
    int pcmBits = 16;
    String outExt = ".mp4", outMime = "video/mp4";
    float gainVal = 1f;
    long videoBaseUs = -1;
    int nrThreshold = 0;
    final float[] nrEnv = new float[]{0f};
    int muxKind = 0;

    int W = 1080, H = 2400, DPI = 480;
    int vtrack = -1, atrack = -1;
    boolean muxStarted = false;
    final Object lock = new Object();
    volatile boolean running = false, paused = false;
    long pauseStart = 0, pausedUsTotal = 0;
    Thread vthread, athread;
    long startTs;

    WindowManager overlayWm;
    LinearLayout overlayBox;
    TextView overlayTime;
    ImageView overlayPause;
    int overlayX = -1, overlayY = -1;
    Handler ui = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel ch = new NotificationChannel(CH, "录屏", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if ("STOP".equals(a)) { stopRecording(); return START_NOT_STICKY; }
        if ("PAUSE".equals(a)) { pauseRecording(); return START_NOT_STICKY; }
        if ("RESUME".equals(a)) { resumeRecording(); return START_NOT_STICKY; }
        if ("START".equals(a) && !RUNNING) {
            startForeground(NID, notif("准备中…"));
            showOverlay();
            startRecording(intent.getIntExtra("code", 0),
                    (Intent) intent.getParcelableExtra("data"));
        }
        if ("START_REUSE".equals(a) && !RUNNING && cachedValid) {
            startForeground(NID, notif("准备中…"));
            showOverlay();
            startRecording(0, null);
        }
        return START_NOT_STICKY;
    }

    Bitmap avatarBitmap() {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            return BitmapFactory.decodeResource(getResources(), R.mipmap.ic_launcher_foreground, o);
        } catch (Throwable t) {
            return null;
        }
    }

    /* MIUI / HyperOS 会把 Icon 里的位图原样画到状态栏；AOSP 仍会单色化，
       so the silhouette resource stays as the fallback for other ROMs. */
    Icon smallIconForSystem() {
        try {
            Bitmap b = avatarBitmap();
            if (b != null) return Icon.createWithBitmap(b);
        } catch (Throwable ignored) {}
        return Icon.createWithResource(this, R.drawable.ic_notif);
    }

    Notification notif(String t) {
        Intent si = new Intent(this, ScreenRecordService.class).setAction("STOP");
        PendingIntent sp = PendingIntent.getService(this, 0, si, PendingIntent.FLAG_IMMUTABLE);
        Intent pi = new Intent(this, ScreenRecordService.class).setAction(paused ? "RESUME" : "PAUSE");
        PendingIntent pp = PendingIntent.getService(this, 1, pi, PendingIntent.FLAG_IMMUTABLE);
        Intent oi = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent op = PendingIntent.getActivity(this, 2, oi, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder nb = new Notification.Builder(this, CH)
                .setContentTitle("リーリア")
                .setContentText(t)
                .setSmallIcon(smallIconForSystem())
                .setLargeIcon(avatarBitmap())
                .setColor(0xFF5B8CFF)
                .setContentIntent(op)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, paused ? "继续" : "暂停", pp).build())
                .addAction(new Notification.Action.Builder(null, "停止", sp).build());
        return nb.build();
    }

    void updateNotif(String t) {
        try { getSystemService(NotificationManager.class).notify(NID, notif(t)); } catch (Exception ignored) {}
    }

    void broadcast(String state, String key, String val) {
        Intent i = new Intent("com.dsh.rec.STATE").setPackage(getPackageName());
        i.putExtra("state", state);
        if (key != null) i.putExtra(key, val);
        sendBroadcast(i);
    }

    void startRecording(int code, Intent data) {
        try {
            SharedPreferences sp = getSharedPreferences("cfg", MODE_PRIVATE);
            int maxW = Integer.parseInt(sp.getString("res", "1080"));
            int fps = Integer.parseInt(sp.getString("fps", "30"));
            int br = Integer.parseInt(sp.getString("br", "8000000"));
            int aud = Integer.parseInt(sp.getString("aud", "0"));
            String vc = sp.getString("vc", "video/avc");
            int cont = Integer.parseInt(sp.getString("cont", "0"));
            String af = sp.getString("af", "0");
            afFmt = af;
            gainVal = Float.parseFloat(sp.getString("gain", "1.0"));
            nrThreshold = Integer.parseInt(sp.getString("nr", "0"));

            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            if (data == null && cachedValid && cachedProjection != null) {
                projection = cachedProjection;
            } else {
                projection = mpm.getMediaProjection(code, data);
                if (projection == null) { fail("投屏授权失败"); return; }
                cachedProjection = projection;
                cachedValid = true;
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() {
                        cachedValid = false;
                        if (running) stopRecording();
                    }
                }, null);
            }

            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            wm.getDefaultDisplay().getRealMetrics(dm);
            DPI = dm.densityDpi;
            W = dm.widthPixels; H = dm.heightPixels;
            if (maxW > 0) {
                if (W >= H) {
                    if (H > maxW) { W = W * maxW / H; H = maxW; }
                } else {
                    if (W > maxW) { H = H * maxW / W; W = maxW; }
                }
            }
            W &= ~1; H &= ~1;

            int muxFmt;
            boolean vp9 = "video/x-vnd.on2.vp9".equals(vc);
            boolean av1 = "video/av01".equals(vc);
            /* WebM only takes VP8/VP9/AV1 video with Vorbis/Opus audio. */
            if (cont == 2 && !(vp9 || av1)) cont = 1;
            if (cont == 2 && !"2".equals(af)) af = "2";
            /* MP4 takes neither Opus/FLAC audio nor VP9/AV1 video. */
            if (cont == 0 && ("2".equals(af) || "3".equals(af))) cont = 1;
            if (cont == 0 && (vp9 || av1)) cont = 1;
            if (cont == 2) { muxFmt = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM; outExt = ".webm"; outMime = "video/webm"; }
            else if (cont == 1) { outExt = ".mkv"; outMime = "video/x-matroska"; mkvMode = true; muxFmt = -1; }
            else { muxFmt = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4; outExt = ".mp4"; outMime = "video/mp4"; }
            muxKind = cont;
            tmpFile = new File(getCacheDir(), "rec-" + System.currentTimeMillis() + outExt);

            usePcm = "1".equals(af) && aud != 2;
            if (aud != 2) setupAudio(aud);
            setupVideo(fps, br, vc);
            if (!mkvMode) muxer = new MediaMuxer(tmpFile.getAbsolutePath(), muxFmt);

            running = true; RUNNING = true; startTs = System.currentTimeMillis();
            updateNotif("录制中 00:00");
            startThreads();
            ui.post(ticker);
        } catch (Exception e) {
            fail(e.toString());
        }
    }

    final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long ms = System.currentTimeMillis() - startTs - pausedUsTotal / 1000;
            if (paused) ms -= (System.currentTimeMillis() - pauseStart);
            if (ms < 0) ms = 0;
            updateNotif((paused ? "已暂停 " : "录制中 ") + String.format("%02d:%02d", ms / 60000, (ms / 1000) % 60));
            updateOverlay(ms);
            Intent ti = new Intent("com.dsh.rec.STATE").setPackage(getPackageName());
            ti.putExtra("state", "tick");
            ti.putExtra("ms", ms);
            sendBroadcast(ti);
            ui.postDelayed(this, 1000);
        }
    };

    void setupAudio(int mode) throws Exception {
        hasAudio = true;
        if (!usePcm) {
        String amime = MediaFormat.MIMETYPE_AUDIO_AAC;
        if ("2".equals(afFmt)) amime = MediaFormat.MIMETYPE_AUDIO_OPUS;
        else if ("3".equals(afFmt)) amime = MediaFormat.MIMETYPE_AUDIO_FLAC;
        MediaFormat f = MediaFormat.createAudioFormat(amime, SR, 2);
        if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(amime)) {
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        }
        f.setInteger(MediaFormat.KEY_BIT_RATE, "3".equals(afFmt) ? 0 : 192000);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768);
        acodec = MediaCodec.createEncoderByType(amime);
        acodec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        acodec.start();
        } else {
            wavFile = new File(getCacheDir(), "rec-" + System.currentTimeMillis() + ".wav");
            wavRaf = new RandomAccessFile(wavFile, "rw");
            wavRaf.setLength(0);
            wavRaf.write(new byte[44]);
            pcmBytes = 0;
        }

        AudioFormat af = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SR)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
        int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder ab = new AudioRecord.Builder()
                .setAudioFormat(af)
                .setBufferSizeInBytes(Math.max(min * 2, 32768));
        if (mode == 0 || mode == 3) {
            AudioPlaybackCaptureConfiguration cfg =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            ab.setAudioPlaybackCaptureConfig(cfg);
        } else {
            ab.setAudioSource(MediaRecorder.AudioSource.MIC);
        }
        arecord = ab.build();
        if (mode == 3) {
            AudioFormat mf = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            micRec = new AudioRecord.Builder()
                    .setAudioFormat(mf)
                    .setBufferSizeInBytes(32768)
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .build();
            micBuf = new byte[32768];
        }
    }

    void applyNr(byte[] pcm, int len) {
        if (nrThreshold <= 0) return;
        for (int i = 0; i + 1 < len; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            int a = s < 0 ? -s : s;
            nrEnv[0] = Math.max(a, nrEnv[0] * 0.995f);
            float g = nrEnv[0] < nrThreshold ? (nrEnv[0] / nrThreshold) : 1f;
            int v = (int) (s * g);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            pcm[i] = (byte) v;
            pcm[i + 1] = (byte) (v >> 8);
        }
    }

    static void applyGain(byte[] pcm, int len, float g) {
        if (g == 1f) return;
        for (int i = 0; i + 1 < len; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            int v = (int) (s * g);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            pcm[i] = (byte) v;
            pcm[i + 1] = (byte) (v >> 8);
        }
    }

    static void mixMonoInto(byte[] dst, int dstLen, byte[] mono, int monoLen) {
        int samples = Math.min(dstLen / 4, monoLen / 2);
        for (int i = 0; i < samples; i++) {
            int b = (short) ((mono[i * 2] & 0xFF) | (mono[i * 2 + 1] << 8));
            for (int ch = 0; ch < 2; ch++) {
                int o = i * 4 + ch * 2;
                int a = (short) ((dst[o] & 0xFF) | (dst[o + 1] << 8));
                int v = a + b;
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                dst[o] = (byte) v;
                dst[o + 1] = (byte) (v >> 8);
            }
        }
    }

    void setupVideo(int fps, int br, String mime) throws Exception {
        MediaFormat f = MediaFormat.createVideoFormat(mime, W, H);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, br);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        try {
            vcodec = MediaCodec.createEncoderByType(mime);
            vcodec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        } catch (Exception e) {
            f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, br);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            vcodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            vcodec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        }
        vsurface = vcodec.createInputSurface();
        vcodec.start();
        vdisplay = projection.createVirtualDisplay("dshrec", W, H, DPI,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, vsurface, null, null);
    }

    void startThreads() {
        if (hasAudio) {
            athread = new Thread(this::audioLoop, "arec");
            athread.start();
        }
        vthread = new Thread(this::videoLoop, "vrec");
        vthread.start();
    }

    void audioLoop() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            arecord.startRecording();
            if (micRec != null) micRec.startRecording();
            byte[] pcm = new byte[32768];
            long pts = 0;
            if (usePcm) {
                while (running) {
                    int n = arecord.read(pcm, 0, pcm.length);
                    if (micRec != null) {
                        int m = micRec.read(micBuf, 0, micBuf.length);
                        if (m > 0 && n > 0) mixMonoInto(pcm, n, micBuf, m);
                    }
                    applyNr(pcm, n);
                    if (n > 0) applyGain(pcm, n, gainVal);
                    if (paused) continue;
                    if (n > 0) { wavRaf.write(pcm, 0, n); pcmBytes += n; }
                }
                return;
            }
            while (running) {
                if (paused) {
                    try { arecord.read(pcm, 0, pcm.length); } catch (Exception ignored) {}
                    Thread.sleep(30);
                    continue;
                }
                int n = arecord.read(pcm, 0, pcm.length);
                if (n > 0 && micRec != null) {
                    int m = micRec.read(micBuf, 0, micBuf.length);
                    if (m > 0 && n > 0) mixMonoInto(pcm, n, micBuf, m);
                }
                applyNr(pcm, n);
                if (n > 0) applyGain(pcm, n, gainVal);
                int idx = acodec.dequeueInputBuffer(10000);
                if (idx >= 0) {
                    ByteBuffer ib = acodec.getInputBuffer(idx);
                    ib.clear();
                    if (n > 0) {
                        ib.put(pcm, 0, n);
                        acodec.queueInputBuffer(idx, 0, n, pts, 0);
                        pts += n / 4 * 1000000L / SR;
                    } else {
                        acodec.queueInputBuffer(idx, 0, 0, pts, 0);
                    }
                }
                drain(acodec, false);
            }
            int idx = acodec.dequeueInputBuffer(200000);
            if (idx >= 0) acodec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(acodec, true);
        } catch (Exception e) {
            fail("audio: " + e);
        }
    }

    void videoLoop() {
        try { drain(vcodec, true); } catch (Exception e) { fail("video: " + e); }
    }

    void drain(MediaCodec c, boolean waitEos) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int idx = c.dequeueOutputBuffer(info, 200000);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!waitEos) return;
                continue;
            } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                addTrack(c, c.getOutputFormat());
            } else if (idx >= 0) {
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && c == vcodec) {
                    boolean willWrite = mkvMode ? (mkv != null) : (muxStarted && vtrack >= 0);
                    if (willWrite) {
                        if (videoBaseUs < 0) videoBaseUs = info.presentationTimeUs;
                        long adjUs = pausedUsTotal * 1000
                                + (paused ? (System.currentTimeMillis() - pauseStart) * 1000 : 0);
                        long rel = info.presentationTimeUs - videoBaseUs - adjUs;
                        info.presentationTimeUs = Math.max(0, rel);
                    }
                }
                if (info.size > 0) {
                    ByteBuffer bb = c.getOutputBuffer(idx);
                    if (bb != null) {
                        bb.position(info.offset);
                        bb.limit(info.offset + info.size);
                        if (mkvMode) {
                            synchronized (lock) {
                                if (mkv != null) {
                                    try {
                                        byte[] buf = new byte[info.size];
                                        bb.position(info.offset);
                                        bb.get(buf);
                                        boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 || c == acodec;
                                        mkv.writeSample(c == vcodec ? 1 : 2, info.presentationTimeUs, buf, 0, buf.length, key);
                                    } catch (Exception ignored) {}
                                }
                            }
                        } else {
                            int t = (c == acodec) ? atrack : vtrack;
                            synchronized (lock) {
                                if (muxStarted && t >= 0) {
                                    try { muxer.writeSampleData(t, bb, info); } catch (Exception ignored) {}
                                }
                            }
                        }
                    }
                }
                c.releaseOutputBuffer(idx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            }
        }
    }

    void addTrack(MediaCodec c, MediaFormat f) {
        synchronized (lock) {
            if (mkvMode) {
                if (c == vcodec) mkvVFmt = f; else mkvAFmt = f;
                boolean ready = mkvVFmt != null && (!hasAudio || usePcm || mkvAFmt != null);
                if (ready && mkv == null) {
                    try {
                        MkvWriter.Track vt = mkvVideoTrack(mkvVFmt);
                        MkvWriter.Track at = mkvAFmt != null ? mkvAudioTrack(mkvAFmt) : null;
                        mkv = new MkvWriter(tmpFile, vt, at);
                        mkvStarted = true;
                    } catch (Exception e) { fail("mkv: " + e); }
                }
                return;
            }
            if (c == acodec) atrack = muxer.addTrack(f);
            else vtrack = muxer.addTrack(f);
            boolean ready = vtrack >= 0 && (!hasAudio || usePcm || atrack >= 0);
            if (ready && !muxStarted) { muxer.start(); muxStarted = true; }
        }
    }

    static String mimeOf(MediaFormat f) { return f.getString(MediaFormat.KEY_MIME); }

    MkvWriter.Track mkvVideoTrack(MediaFormat f) throws Exception {
        MkvWriter.Track t = new MkvWriter.Track();
        t.number = 1; t.type = 1;
        t.width = f.getInteger(MediaFormat.KEY_WIDTH);
        t.height = f.getInteger(MediaFormat.KEY_HEIGHT);
        String m = mimeOf(f);
        if (m.contains("avc")) {
            t.codecId = "V_MPEG4/ISO/AVC";
            t.privateData = avcC(f);
        } else if (m.contains("hevc")) {
            t.codecId = "V_MPEGH/ISO/HEVC";
            t.privateData = hvcC(f);
        } else if (m.contains("vp9") || m.contains("vp8")) {
            t.codecId = m.contains("vp8") ? "V_VP8" : "V_VP9";
        } else if (m.contains("av01")) {
            t.codecId = "V_AV1";
            ByteBuffer c = f.getByteBuffer("csd-0");
            if (c != null) {
                c.rewind();
                byte[] b = new byte[c.remaining()];
                c.get(b);
                t.privateData = b;
            }
        } else {
            t.codecId = "V_MPEG4/ISO/AVC";
            t.privateData = avcC(f);
        }
        return t;
    }

    static byte[] avcC(MediaFormat f) {
        ByteBuffer spsb = f.getByteBuffer("csd-0");
        ByteBuffer ppsb = f.getByteBuffer("csd-1");
        spsb.rewind(); ppsb.rewind();
        byte[] s = new byte[spsb.remaining()]; spsb.get(s);
        byte[] p = new byte[ppsb.remaining()]; ppsb.get(p);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(1);
        if (s.length >= 4) { o.write(s[1]); o.write(s[2]); o.write(s[3]); }
        else { o.write(0x42); o.write(0xC0); o.write(0x1E); }
        o.write(0xFF); o.write(0xE1);
        o.write((s.length >> 8) & 0xFF); o.write(s.length & 0xFF);
        o.write(s, 0, s.length);
        o.write(1);
        o.write((p.length >> 8) & 0xFF); o.write(p.length & 0xFF);
        o.write(p, 0, p.length);
        return o.toByteArray();
    }

    static byte[] hvcC(MediaFormat f) {
        ByteBuffer vpsb = f.getByteBuffer("csd-0");
        vpsb.rewind();
        byte[] v = new byte[vpsb.remaining()]; vpsb.get(v);
        return v;
    }

    MkvWriter.Track mkvAudioTrack(MediaFormat f) {
        MkvWriter.Track t = new MkvWriter.Track();
        t.number = 2; t.type = 2;
        t.sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        t.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        String am = mimeOf(f);
        if (am != null && am.contains("opus")) {
            t.codecId = "A_OPUS";
        } else if (am != null && am.contains("flac")) {
            t.codecId = "A_FLAC";
        } else {
            t.codecId = "A_AAC";
        }
        ByteBuffer csd = f.getByteBuffer("csd-0");
        if (csd != null) {
            int n = csd.capacity();
            byte[] c = new byte[n];
            csd.rewind();
            csd.get(c, 0, n);
            if (t.codecId.equals("A_FLAC") && n > 42 && c[0] == 'f' && c[1] == 'L' && c[2] == 'a' && c[3] == 'C') {
                /* MKV wants the bare STREAMINFO block, not the fLaC header. */
                byte[] si = new byte[34];
                System.arraycopy(c, n - 34, si, 0, 34);
                c = si;
            }
            t.privateData = c;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(n, 6); i++) sb.append(String.format("%02x ", c[i] & 0xFF));
            android.util.Log.d("DSHRec", "aac csd len=" + n + " [" + sb + "]");
        }
        return t;
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    void showOverlay() {
        if (overlayBox != null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return;
        if (overlayWm == null) overlayWm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (overlayWm == null) return;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackgroundResource(R.drawable.overlay_bg);
        box.setPadding(dp(12), dp(8), dp(8), dp(8));

        ImageView dot = new ImageView(this);
        dot.setImageResource(R.mipmap.ic_launcher_foreground);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(16), dp(16));
        dlp.rightMargin = dp(8);
        box.addView(dot, dlp);

        overlayTime = new TextView(this);
        overlayTime.setTextColor(Color.WHITE);
        overlayTime.setTextSize(13f);
        overlayTime.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        overlayTime.setText("00:00");
        overlayTime.setMinWidth(dp(46));
        overlayTime.setGravity(Gravity.CENTER);
        box.addView(overlayTime);

        overlayPause = new ImageView(this);
        overlayPause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        overlayPause.setColorFilter(Color.WHITE);
        overlayPause.setBackgroundResource(R.drawable.overlay_btn);
        overlayPause.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(30), dp(30));
        plp.leftMargin = dp(10);
        overlayPause.setOnClickListener(v -> {
            if (paused) resumeRecording(); else pauseRecording();
            refreshOverlay();
        });
        box.addView(overlayPause, plp);

        ImageView stopBtn = new ImageView(this);
        stopBtn.setImageResource(R.drawable.ic_stop);
        stopBtn.setColorFilter(0xFFFF4D6A);
        stopBtn.setBackgroundResource(R.drawable.overlay_btn);
        stopBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(30), dp(30));
        slp.leftMargin = dp(8);
        stopBtn.setOnClickListener(v -> stopRecording());
        box.addView(stopBtn, slp);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = overlayX >= 0 ? overlayX : dp(12);
        lp.y = overlayY >= 0 ? overlayY : dp(96);

        final float[] down = new float[2];
        final int[] base = new int[2];
        box.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = e.getRawX();
                    down[1] = e.getRawY();
                    base[0] = lp.x;
                    base[1] = lp.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lp.x = base[0] + (int) (e.getRawX() - down[0]);
                    lp.y = base[1] + (int) (e.getRawY() - down[1]);
                    overlayX = lp.x;
                    overlayY = lp.y;
                    try { overlayWm.updateViewLayout(box, lp); } catch (Exception ignored) {}
                    return true;
                default:
                    return false;
            }
        });

        try {
            overlayWm.addView(box, lp);
            overlayBox = box;
        } catch (Exception ignored) {}
    }

    void refreshOverlay() {
        if (overlayPause == null) return;
        try { overlayPause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause); } catch (Exception ignored) {}
    }

    void updateOverlay(long ms) {
        if (overlayTime == null) return;
        try {
            overlayTime.setText(String.format("%02d:%02d", ms / 60000, (ms / 1000) % 60));
        } catch (Exception ignored) {}
    }

    void hideOverlay() {
        if (overlayBox == null) return;
        try { if (overlayWm != null) overlayWm.removeView(overlayBox); } catch (Exception ignored) {}
        overlayBox = null;
        overlayTime = null;
        overlayPause = null;
    }

    void pauseRecording() {
        if (!running || paused) return;
        paused = true;
        pauseStart = System.currentTimeMillis();
        try { if (vdisplay != null) { vdisplay.release(); vdisplay = null; } } catch (Exception ignored) {}
        updateNotif("已暂停");
        refreshOverlay();
        broadcast("paused", null, null);
    }

    void resumeRecording() {
        if (!running || !paused) return;
        pausedUsTotal += System.currentTimeMillis() - pauseStart;
        paused = false;
        try {
            vdisplay = projection.createVirtualDisplay("dshrec", W, H, DPI,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, vsurface, null, null);
        } catch (Exception ignored) {}
        updateNotif("录制中");
        refreshOverlay();
        broadcast("resumed", null, null);
    }

    void stopRecording() {
        if (!running) { stopSelf(); return; }
        hideOverlay();
        running = false; RUNNING = false;
        ui.removeCallbacks(ticker);
        try { if (vcodec != null) vcodec.signalEndOfInputStream(); } catch (Exception ignored) {}
        try { if (athread != null) athread.join(2500); } catch (Exception ignored) {}
        try { if (vthread != null) vthread.join(2500); } catch (Exception ignored) {}
        try { if (arecord != null) { arecord.stop(); arecord.release(); } } catch (Exception ignored) {}
        try { if (micRec != null) { micRec.stop(); micRec.release(); } } catch (Exception ignored) {}
        try { if (vdisplay != null) vdisplay.release(); } catch (Exception ignored) {}
        try { if (acodec != null) { acodec.stop(); acodec.release(); } } catch (Exception ignored) {}
        try { if (vcodec != null) { vcodec.stop(); vcodec.release(); } } catch (Exception ignored) {}
        try { if (vsurface != null) vsurface.release(); } catch (Exception ignored) {}
        try {
            synchronized (lock) {
                if (mkvMode) {
                    if (mkv != null) mkv.close();
                } else if (muxer != null) { if (muxStarted) muxer.stop(); muxer.release(); }
            }
        } catch (Exception ignored) {}
        // 保留 projection 供下次复用；只在进程结束时释放

        if (usePcm) closeWav();
        boolean ok = tmpFile != null && tmpFile.exists() && tmpFile.length() > 0;
        if (ok) publish(tmpFile);
        if (usePcm && wavFile != null && wavFile.exists() && wavFile.length() > 44) publishWav(wavFile);
        broadcast(ok ? "saved" : "error", "msg", ok ? "" : "文件为空");
        stopForeground(true);
        stopSelf();
    }

    void publish(File f) {
        Uri uri = null;
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.DISPLAY_NAME, f.getName());
            v.put(MediaStore.Video.Media.MIME_TYPE, outMime);
            v.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DSH录屏");
            v.put(MediaStore.Video.Media.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return;
            InputStream in = new FileInputStream(f);
            OutputStream out = getContentResolver().openOutputStream(uri);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Video.Media.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            f.delete();
        } catch (Exception e) {
            try { if (uri != null) getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
        }
    }

    void closeWav() {
        try {
            if (wavRaf == null) return;
            wavRaf.seek(0);
            wavRaf.write(wavHeader(pcmBytes, SR, 2, pcmBits));
            wavRaf.close();
        } catch (Exception ignored) {}
    }

    static byte[] wavHeader(long dataLen, int rate, int ch, int bits) {
        int byteRate = rate * ch * bits / 8;
        int blockAlign = ch * bits / 8;
        byte[] h = new byte[44];
        System.arraycopy("RIFF".getBytes(), 0, h, 0, 4);
        putInt(h, 4, (int) (36 + dataLen));
        System.arraycopy("WAVE".getBytes(), 0, h, 8, 4);
        System.arraycopy("fmt ".getBytes(), 0, h, 12, 4);
        putInt(h, 16, 16);
        putShort(h, 20, 1);
        putShort(h, 22, ch);
        putInt(h, 24, rate);
        putInt(h, 28, byteRate);
        putShort(h, 32, blockAlign);
        putShort(h, 34, bits);
        System.arraycopy("data".getBytes(), 0, h, 36, 4);
        putInt(h, 40, (int) dataLen);
        return h;
    }

    static void putInt(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o+1] = (byte) (v >> 8); b[o+2] = (byte) (v >> 16); b[o+3] = (byte) (v >> 24);
    }

    static void putShort(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o+1] = (byte) (v >> 8);
    }

    void publishWav(File f) {
        Uri uri = null;
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, f.getName());
            v.put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav");
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/DSH录屏");
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return;
            InputStream in = new FileInputStream(f);
            OutputStream out = getContentResolver().openOutputStream(uri);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Audio.Media.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            f.delete();
        } catch (Exception e) {
            try { if (uri != null) getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
        }
    }

    void fail(String msg) {
        running = false; RUNNING = false;
        ui.removeCallbacks(ticker);
        broadcast("error", "msg", msg);
        try { stopForeground(true); } catch (Exception ignored) {}
        stopSelf();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        hideOverlay();
        if (running) stopRecording();
        try { if (cachedProjection != null) cachedProjection.stop(); } catch (Exception ignored) {}
        cachedValid = false;
        cachedProjection = null;
    }
}

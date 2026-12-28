package com.dsh.rec;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 后期处理：把 ffmpeg 的常用编辑动作包成几个方法。
 * 裁剪与拼接走 MediaMuxer（无损、不重编码）；这里放的是必须重编码才行的效果。
 */
public final class FfProcessor {

    public interface Callback {
        void done(boolean ok, String message, File output);
    }

    private FfProcessor() {
    }

    private static String q(String s) {
        return "\"" + s.replace("\"", "\\\"") + "\"";
    }

    private static void exec(List<String> args, File out, Callback cb) {
        final String[] argv = args.toArray(new String[0]);
        new Thread(() -> {
            int code;
            String msg;
            try {
                code = FfNative.exec(argv);
                msg = code == 0 ? "" : ("ffmpeg 退出码 " + code);
            } catch (Throwable t) {
                code = -1;
                msg = String.valueOf(t);
            }
            cb.done(code == 0, msg, code == 0 ? out : null);
        }, "ffproc").start();
    }

    /** 淡入淡出：视频用 fade，音频用 afade，秒数按片长自动收尾。 */
    public static void fade(File in, File out, double durationSec, double fadeSec, Callback cb) {
        double fin = Math.max(0.1, fadeSec);
        double fout = Math.max(0.1, durationSec - fadeSec);
        if (fout <= 0.1) fout = Math.max(0.1, durationSec / 2);
        String vf = String.format(Locale.US, "fade=t=in:st=0:d=%.2f,fade=t=out:st=%.2f:d=%.2f", fin, fout, fin);
        String af = String.format(Locale.US, "afade=t=in:st=0:d=%.2f,afade=t=out:st=%.2f:d=%.2f", fin, fout, fin);
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i"); a.add(q(in.getAbsolutePath()));
        a.add("-vf"); a.add(q(vf));
        a.add("-af"); a.add(q(af));
        a.add("-c:v"); a.add("mpeg4");
                a.add("-c:a"); a.add("aac");
        a.add("-b:a"); a.add("192k");
        a.add(q(out.getAbsolutePath()));
        exec(a, out, cb);
    }

    /** 变速：视频改 PTS，音频用 atempo（单步限制 0.5~2.0，超出则串联）。 */
    public static void speed(File in, File out, double factor, Callback cb) {
        if (factor <= 0.1) factor = 1.0;
        double v = 1.0 / factor;
        String vf = String.format(Locale.US, "setpts=%.4f*PTS", v);
        StringBuilder at = new StringBuilder();
        double f = factor;
        while (f > 2.0) { at.append("atempo=2.0,"); f /= 2.0; }
        while (f < 0.5) { at.append("atempo=0.5,"); f /= 0.5; }
        at.append(String.format(Locale.US, "atempo=%.4f", f));
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i"); a.add(q(in.getAbsolutePath()));
        a.add("-vf"); a.add(q(vf));
        a.add("-af"); a.add(q(at.toString()));
        a.add("-c:v"); a.add("mpeg4");
                a.add("-c:a"); a.add("aac");
        a.add(q(out.getAbsolutePath()));
        exec(a, out, cb);
    }

    /** 音量：正数放大，负数衰减，单位分贝。 */
    public static void volume(File in, File out, double db, Callback cb) {
        String af = String.format(Locale.US, "volume=%.2fdB", db);
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i"); a.add(q(in.getAbsolutePath()));
        a.add("-af"); a.add(q(af));
        a.add("-c:v"); a.add("copy");
        a.add("-c:a"); a.add("aac");
        a.add(q(out.getAbsolutePath()));
        exec(a, out, cb);
    }

    /** 转封装：只换容器，不重编码。 */
    public static void remux(File in, File out, Callback cb) {
        List<String> a = new ArrayList<>();
        a.add("-y");
        a.add("-i"); a.add(q(in.getAbsolutePath()));
        a.add("-c"); a.add("copy");
        a.add(q(out.getAbsolutePath()));
        exec(a, out, cb);
    }
}

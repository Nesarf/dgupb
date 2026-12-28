package com.dsh.rec;

/**
 * 自建 ffmpeg 的入口。libffmpegcli.so 里打包了 ffmpeg 主体加 x264，
 * 对外只暴露一个同步方法：给它 argv，它跑完返回退出码。
 * 调用方负责放到后台线程。
 */
public final class FfNative {

    private static boolean loaded = false;
    private static String loadError = null;

    static {
        try {
            System.loadLibrary("ffmpegcli");
            loaded = true;
        } catch (Throwable t) {
            loadError = t.toString();
        }
    }

    private FfNative() {
    }

    public static boolean ready() {
        return loaded;
    }

    public static String loadError() {
        return loadError;
    }

    /** 参数不含 "ffmpeg" 本身，例如 new String[]{"-y","-i","in.mp4","out.mp4"}。 */
    public static native int run(String[] args);

    /** 便于调用方拼一条命令。 */
    public static int exec(String... args) {
        if (!loaded) return -1;
        String[] full = new String[args.length + 1];
        full[0] = "ffmpeg";
        System.arraycopy(args, 0, full, 1, args.length);
        return run(full);
    }
}

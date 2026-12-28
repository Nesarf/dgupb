package com.arthenica.smartexception.java;

/*
 * 最小替身：ffmpeg-kit 只调用 Exceptions.getStackTraceString(Throwable)。
 * 上游 smart-exception-java 的 jar 里只有这一个类，却还引用 smartexception
 * 核心包的另外五个类，而那些并不在同一个 artifact 里，导致运行时
 * ClassNotFoundException。这里给出一份自洽实现，语义等价于把堆栈打成字符串。
 */
public final class Exceptions {

    private Exceptions() {
    }

    public static String getStackTraceString(Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        java.io.StringWriter sw = new java.io.StringWriter();
        java.io.PrintWriter pw = new java.io.PrintWriter(sw);
        throwable.printStackTrace(pw);
        pw.flush();
        return sw.toString();
    }

    /**
     * 上游用它声明「哪些包算自己的代码」，只影响堆栈里类名的裁剪方式。
     * 这里接受调用即可，不必保存状态。
     */
    public static void registerRootPackage(String rootPackage) {
    }
}

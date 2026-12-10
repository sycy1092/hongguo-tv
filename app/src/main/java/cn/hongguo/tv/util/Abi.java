package cn.hongguo.tv.util;

import android.os.Build;

/**
 * 当前进程的位宽。
 *
 * <p>{@code Process.is64Bit()} 是 API 23 才有的，Android 5.1 的盒子只到 22；
 * 早期盒子（例如荣耀 HiTV-M1）本来就是 32 位固件，签名 so 也只能按 32 位加载。
 * 这里统一一个入口，避免每个调用点各写一遍兼容分支。
 */
public final class Abi {
    private Abi() {}

    private static Boolean cached;

    public static synchronized boolean process64Bit() {
        if (cached != null) return cached;
        boolean value;
        if (Build.VERSION.SDK_INT >= 23) {
            value = android.os.Process.is64Bit();
        } else {
            // os.arch 反映进程本身：64 位进程报 aarch64 / x86_64，32 位兼容进程报 armv7l。
            String arch = System.getProperty("os.arch", "");
            value = arch != null && arch.contains("64");
        }
        cached = value;
        return value;
    }
}

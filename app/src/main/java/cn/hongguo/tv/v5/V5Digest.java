package cn.hongguo.tv.v5;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * SDK digest 的真机入口：加载随包的 libhongguo_signer.so，找到加载基址，
 * 调 C 桥（app/src/main/cpp/v5digest.c）里的 nativeDigest。
 *
 * 桌面端用 unicorn 模拟同一颗镜像；偏移 0x2aac34 是镜像内的 digest 入口，
 * 0x3c8288 是它要求的 vtable。
 */
public final class V5Digest {

    private static final String LIBRARY = "libhongguo_signer.so";
    private static volatile long base;
    private static volatile boolean ready;

    static {
        System.loadLibrary("hongguo_v5");
    }

    private static native byte[] nativeDigest(long base, byte[] payload, int selector, int seconds);

    private V5Digest() {}

    /** 幂等初始化：加载 so 并记录基址。 */
    public static synchronized boolean initialize(Context context) {
        if (ready) return base != 0;
        File library = new File(context.getApplicationInfo().nativeLibraryDir, LIBRARY);
        if (!library.isFile()) return false;
        try {
            System.loadLibrary("c++_shared");
        } catch (Throwable ignored) {
        }
        try {
            System.load(library.getAbsolutePath());
        } catch (Throwable ignored) {
            // 已经加载过会抛，属预期。
        }
        base = baseAddress(library);
        ready = true;
        return base != 0;
    }

    /** 返回 20 字节 proof；未初始化或调用失败返回 null。 */
    public static byte[] digest(byte[] payload, int selector, int seconds) {
        if (!ready || base == 0 || payload == null || payload.length != 52) return null;
        try {
            return nativeDigest(base, payload, selector, seconds);
        } catch (Throwable error) {
            return null;
        }
    }

    private static long baseAddress(File library) {
        String suffix = "/" + library.getName();
        long lowest = 0;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.endsWith(suffix)) continue;
                int dash = line.indexOf('-');
                if (dash <= 0) continue;
                long start = Long.parseLong(line.substring(0, dash).trim(), 16);
                if (lowest == 0 || start < lowest) lowest = start;
            }
        } catch (Exception ignored) {
        }
        return lowest;
    }
}

package cn.hongguo.phone.ui;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;

/**
 * 临时验证：从本进程已加载的 libhongguo_signer.so 里调 SDK 的 digest 核心。
 *
 * 桌面端用 unicorn 模拟同一颗镜像，入口是 BASE+0x2aac34，参数是
 * {vtable(8), capacity(4), length(4), data(8)}，返回 24 字节结构体（经 X8 间接返回）。
 * 真机镜像与桌面端 sdk-assets/74332/libmetasec_ml.so 字节完全相同，所以偏移通用。
 * 结构体返回交给 C 桥（app/src/main/cpp/v5digest.c）处理，JNA 在这条 ABI 上不靠谱。
 */
final class V5DigestSpike {

    private static final String TAG = "HgV5Spike";

    static native byte[] nativeDigest(long base, byte[] payload, int selector, int seconds);

    static {
        System.loadLibrary("hongguo_v5");
    }

    private V5DigestSpike() {}

    static void run(File library, File out) {
        StringBuilder report = new StringBuilder();
        try {
            ensureLoaded(library);
            long base = baseAddress(library);
            report.append("library=").append(library.getAbsolutePath()).append('\n');
            report.append("base=0x").append(Long.toHexString(base)).append('\n');
            if (base == 0) {
                write(out, report.append("RESULT missing-mapping\n").toString());
                return;
            }
            report.append("v0=").append(digest(base, payloadA(), 0, 1700000000L)).append('\n');
            report.append("v1=").append(digest(base, payloadA(), 5, 1700000000L)).append('\n');
            report.append("v2=").append(digest(base, payloadB(), 0, 1700000123L)).append('\n');
            report.append("RESULT done\n");
        } catch (Throwable error) {
            Log.w(TAG, "spike failed", error);
            report.append("RESULT failed ").append(error.getClass().getSimpleName())
                    .append(':').append(error.getMessage()).append('\n');
        }
        write(out, report.toString());
    }

    private static byte[] payloadA() {
        byte[] out = new byte[52];
        for (int i = 0; i < 52; i++) out[i] = (byte) i;
        return out;
    }

    private static byte[] payloadB() {
        byte[] out = new byte[52];
        for (int i = 0; i < 52; i++) out[i] = (byte) ((i * 7 + 3) & 0xFF);
        return out;
    }

    private static String digest(long base, byte[] payload, int selector, long seconds) {
        byte[] value = nativeDigest(base, payload, selector, (int) seconds);
        if (value == null || value.length != 20) {
            return "unexpected(len=" + (value == null ? -1 : value.length) + ")";
        }
        return hex(value);
    }

    /** 从 /proc/self/maps 找库的映射起点。 */
    private static long baseAddress(File library) throws Exception {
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
        }
        return lowest;
    }

    private static void ensureLoaded(File library) {
        try {
            System.loadLibrary("c++_shared");
        } catch (Throwable ignored) {
        }
        try {
            System.load(library.getAbsolutePath());
        } catch (Throwable ignored) {
            // 已经加载过会抛，这里是预期路径。
        }
    }

    private static String hex(byte[] value) {
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte b : value) text.append(String.format("%02x", b));
        return text.toString();
    }

    private static void write(File out, String text) {
        try (FileWriter writer = new FileWriter(out, true)) {
            writer.write(text);
        } catch (Exception error) {
            Log.w(TAG, "write failed", error);
        }
    }
}

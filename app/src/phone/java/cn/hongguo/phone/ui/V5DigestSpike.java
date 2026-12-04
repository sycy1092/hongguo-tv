package cn.hongguo.phone.ui;

import android.util.Log;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.Arrays;
import java.util.List;

/**
 * 临时验证：直接从本进程已加载的 libhongguo_signer.so 里调 SDK 的 digest 核心。
 *
 * 桌面端用 unicorn 模拟这颗 ARM64 镜像，调用入口是 BASE+0x2aac34，参数是一个
 * {vtable(8), capacity(4), length(4), data(8)} 结构体，返回值同样 24 字节、经 X8 间接返回。
 * 真机镜像与桌面端 sdk-assets/74332/libmetasec_ml.so 字节完全相同，所以偏移通用。
 */
final class V5DigestSpike {

    private static final String TAG = "HgV5Spike";
    private static final long DIGEST_OFFSET = 0x2aac34L;
    private static final long VTABLE_OFFSET = 0x3c8288L;

    /** 与桌面端 struct.pack('<QIIQ', ...) 对应。 */
    public static class Slice extends Structure {
        public long first;
        public int capacity;
        public int length;
        public Pointer data;

        @Override protected List<String> getFieldOrder() {
            return Arrays.asList("first", "capacity", "length", "data");
        }
    }

    private V5DigestSpike() {}

    /** 实验：不做 digest/会话交换，直接用本机 SDK 签名打 v5 主机的取流路由。 */
    static void probeV5Host(android.content.Context context, String vidArg, File out) {
        StringBuilder report = new StringBuilder();
        try {
            String vid = vidArg == null ? "" : vidArg.trim();
            File vidFile = new File(context.getExternalFilesDir(null), "vid.txt");
            if (vidFile.isFile()) {
                try (BufferedReader reader = new BufferedReader(new FileReader(vidFile))) {
                    String line = reader.readLine();
                    if (line != null && line.contains(" ")) vid = line.substring(line.indexOf(' ') + 1).trim();
                }
            }
            report.append("vid=").append(vid).append('\n');
            if (vid.isEmpty()) {
                write(out, report.append("RESULT no-vid\n").toString());
                return;
            }
            org.json.JSONObject biz = new org.json.JSONObject();
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 1024);
            org.json.JSONObject map = new org.json.JSONObject();
            map.put("1004", new org.json.JSONArray().put(vid));
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("mixed_video_id_map", map);
            body.put("dr_scene", "player");
            cn.hongguo.tv.api.Api api = new cn.hongguo.tv.api.Api(context);
            String host = "api5-normal-sinfonlineb.fqnovel.com";
            org.json.JSONObject reply = api.v5Post(host, "/novel/player/multi_video_model/player/v1", body);
            report.append("host=").append(host).append(" code=").append(reply.optInt("code", -1)).append('\n');
            write(out, report.append("RESULT v5-host-done\n").toString());
        } catch (Throwable error) {
            write(out, report.append("RESULT v5-host-failed ").append(error.getClass().getSimpleName())
                    .append(':').append(String.valueOf(error.getMessage())).append('\n').toString());
        }
    }

    static void run(File library, File out) {
        StringBuilder report = new StringBuilder();
        try {
            // 必须先把 so 载入进程，/proc/self/maps 里才有映射。
            ensureLoaded(library);
            long base = baseAddress(library);
            report.append("library=").append(library.getAbsolutePath()).append('\n');
            report.append("base=0x").append(Long.toHexString(base)).append('\n');
            if (base == 0) {
                report.append("RESULT missing-mapping\n");
                write(out, report.toString());
                return;
            }
            report.append("v0-before-call\n").append("").toString();
            write(out, report.toString());
            report.setLength(0);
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
        Memory payloadMemory = new Memory(payload.length + 1);
        payloadMemory.write(0, payload, 0, payload.length);
        payloadMemory.setByte(payload.length, (byte) 0);

        Slice argument = new Slice();
        argument.first = base + VTABLE_OFFSET;
        argument.capacity = payload.length + 1;
        argument.length = payload.length;
        argument.data = payloadMemory;
        argument.write();

        Function function = Function.getFunction(new Pointer(base + DIGEST_OFFSET));
        Slice result = (Slice) function.invoke(Slice.class,
                new Object[]{argument.getPointer(), (long) selector, seconds});
        result.read();
        if (result.length != 20 || result.data == null) {
            return "unexpected(len=" + result.length + ",capacity=" + result.capacity + ")";
        }
        return hex(result.data.getByteArray(0, result.length));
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

package cn.hongguo.tv.v5;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v5 请求组装：设备 profile、SDI/取流报文、统一签名与请求头。
 *
 * 对应桌面端 phone_sdk_bootstrap_v5（prepare_bootstrap / sign_prepared_v5）与
 * phone_account_medusa.device_proof。设备身份用 App 自己的 device_id/iid/cdid，
 * 其余机型字段取真实 Build 信息。
 */
public final class V5Bootstrap {

    public static final String ORIGIN = "https://mssdk.zijieapi.com";
    public static final String PATH = "/sdi/get_token";
    static final String SDK_VERSION = "v04.10.03-ml-android";
    static final long SDK_CODE = 0x040A0300L;

    private static final SecureRandom RANDOM = new SecureRandom();

    public static final class Request {
        public final String url;
        public final Map<String, String> headers;
        public final byte[] body;
        public final int nextLadon;
        Request(String url, Map<String, String> headers, byte[] body, int nextLadon) {
            this.url = url;
            this.headers = headers;
            this.body = body;
            this.nextLadon = nextLadon;
        }
    }

    private V5Bootstrap() {}

    /** 设备 profile：优先用 App 已注册的身份，机型字段取真实设备。 */
    public static Map<String, String> deviceParams(Context context) {
        Map<String, String> params = new LinkedHashMap<>();
        String deviceId = "";
        String iid = "";
        String cdid = "";
        String[] identity = cn.hongguo.tv.account.DeviceIdentity.load(context);
        if (identity != null) {
            deviceId = identity[0];
            iid = identity[1];
            cdid = identity[2];
        }
        DisplayMetrics metrics = metrics(context);
        params.put("aid", "8662");
        params.put("device_id", deviceId);
        params.put("iid", iid);
        params.put("cdid", cdid);
        params.put("device_brand", safe(Build.BRAND, "Honor"));
        params.put("device_type", safe(Build.MODEL, "RMO-AN00"));
        params.put("os_version", String.valueOf(Build.VERSION.RELEASE));
        params.put("os_api", String.valueOf(Build.VERSION.SDK_INT));
        params.put("resolution", metrics.widthPixels + "*" + metrics.heightPixels);
        params.put("dpi", String.valueOf(metrics.densityDpi));
        params.put("rom_version", safe(Build.DISPLAY, "unknown"));
        params.put("channel", "");
        params.put("app_name", "novelread");
        params.put("language", "zh");
        params.put("ssmix", "a");
        params.put("ac", "wifi");
        params.put("pv_player", "");
        params.put("compliance_status", "");
        params.put("klink_egdi", "");
        params.put("host_abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a");
        params.put("version_name", "7.4.3.32");
        params.put("version_code", "74332");
        params.put("manifest_version_code", "74332");
        params.put("update_version_code", "74332");
        params.put("device_platform", "android");
        params.put("os", "android");
        // 播放专用匿名设备（随包 assets/playback-device.json，注册一次即可用）。
        java.io.File override = new java.io.File(context.getExternalFilesDir(null), "v5device.json");
        byte[] overrideBytes = null;
        if (override.isFile()) {
            try {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream input = new java.io.FileInputStream(override)) {
                    byte[] block = new byte[4096];
                    int count;
                    while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
                }
                overrideBytes = buffer.toByteArray();
            } catch (Exception ignored) {
            }
        }
        if (overrideBytes == null) {
            try {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream input = context.getAssets().open("playback-device.json")) {
                    byte[] block = new byte[4096];
                    int count;
                    while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
                }
                overrideBytes = buffer.toByteArray();
            } catch (Exception ignored) {
            }
        }
        if (overrideBytes != null) {
            try {
                java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream input = new java.io.FileInputStream(override)) {
                    byte[] block = new byte[4096];
                    int count;
                    while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
                }
                org.json.JSONObject root = new org.json.JSONObject(new String(overrideBytes, "UTF-8"));
                org.json.JSONObject overrides = root.optJSONObject("params");
                if (overrides != null) {
                    java.util.Iterator<String> keys = overrides.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        params.put(key, String.valueOf(overrides.opt(key)));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return params;
    }

    private static DisplayMetrics metrics(Context context) {
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (manager != null && manager.getDefaultDisplay() != null) {
            manager.getDefaultDisplay().getRealMetrics(metrics);
        }
        return metrics;
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    // -------------------------------------------------------------- bootstrap

    public static Request build(Context context, Map<String, String> params, byte[] signingKey,
                                byte[] exchangeKey, V5Codec.ImageParts image, String token,
                                int previousLadon, long milliseconds, V5Sign.Core core) throws Exception {
        byte[] query = bootstrapQuery(params, milliseconds);
        byte[] plaintext = devicePayload(params, image.unavailable, token);
        byte[] body = V5Codec.exchangeRequest(plaintext, milliseconds, exchangeKey,
                image.exchangeInnerKey, randomBytes(4), RANDOM.nextInt(256));
        byte[] prefix = new byte[]{2, 0, 0, 0, 0, 0, 0, 0};
        return sign(ORIGIN, PATH, params, query, body, prefix, token, previousLadon,
                milliseconds, signingKey, image, core);
    }

    static byte[] bootstrapQuery(Map<String, String> params, long milliseconds) {
        List<String[]> fields = new ArrayList<>();
        fields.add(new String[]{"lc_id", "646637794"});
        fields.add(new String[]{"platform", "android"});
        fields.add(new String[]{"device_platform", "android"});
        fields.add(new String[]{"sdk_ver", SDK_VERSION});
        fields.add(new String[]{"sdk_ver_code", String.valueOf(SDK_CODE)});
        fields.add(new String[]{"app_ver", value(params, "version_name")});
        fields.add(new String[]{"version_code", value(params, "version_code")});
        fields.add(new String[]{"aid", value(params, "aid")});
        fields.add(new String[]{"sdkid", ""});
        fields.add(new String[]{"subaid", ""});
        fields.add(new String[]{"iid", value(params, "iid")});
        fields.add(new String[]{"did", value(params, "device_id")});
        fields.add(new String[]{"bd_did", ""});
        fields.add(new String[]{"client_type", "inhouse"});
        fields.add(new String[]{"region_type", "ml"});
        fields.add(new String[]{"mode", "2"});
        fields.add(new String[]{"full_update_version_code", value(params, "update_version_code")});
        for (String key : new String[]{"os", "ssmix", "_rticket", "cdid", "channel", "app_name",
                "version_name", "manifest_version_code", "update_version_code", "resolution",
                "dpi", "device_type", "device_brand", "language", "os_api", "os_version", "ac",
                "host_abi", "dragon_device_type", "pv_player", "compliance_status",
                "need_personal_recommend", "player_so_load", "is_android_pad_screen",
                "rom_version", "device_id", "klink_egdi"}) {
            String value = "_rticket".equals(key) ? String.valueOf(milliseconds)
                    : ("need_personal_recommend".equals(key) ? "1" : value(params, key));
            fields.add(new String[]{key, value});
        }
        StringBuilder query = new StringBuilder();
        for (String[] field : fields) {
            if (query.length() > 0) query.append('&');
            query.append(percent(field[0])).append('=').append(percent(field[1]));
        }
        return query.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static String value(Map<String, String> params, String key) {
        String found = params.get(key);
        return found == null ? "" : found;
    }

    static String percent(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '*' || c == '-' || c == '.' || c == '_') {
                out.append((char) c);
            } else {
                out.append('%').append(String.format("%02X", c));
            }
        }
        return out.toString();
    }

    /** 统一签名：proof → message → medusa → 头。 */
    static Request sign(String origin, String path, Map<String, String> params, byte[] query,
                        byte[] body, byte[] prefix, String token, int previousLadon, long milliseconds,
                        byte[] signingKey, V5Codec.ImageParts image, V5Sign.Core core) throws Exception {
        int seconds = (int) (milliseconds / 1000);
        byte[] proof = V5Sign.digestV5(query, body, seconds, core);
        byte[] message = message(params, image, query, proof, seconds, milliseconds, token, prefix);
        int keyNonce = RANDOM.nextInt();
        int frameNonce = RANDOM.nextInt();
        String envelope = V5Cipher.envelopeV5(message, V5Sign.sm3(query), proof, seconds,
                keyNonce, frameNonce, signingKey, image.frame, prefix, image.substitutions);
        int nextLadon = V5Ladon.advanceLadon(previousLadon, RANDOM.nextLong() & ~15L, seconds);
        Map<String, String> headers = headers(params, query, body, seconds, envelope, nextLadon, prefix);
        String url = origin + path + "?" + new String(query, StandardCharsets.US_ASCII);
        return new Request(url, headers, body, nextLadon);
    }

    // -------------------------------------------------------------- 报文

    static byte[] devicePayload(Map<String, String> params, String marker, String token) {
        int[] stringFields = {1, 19, 20, 23, 28, 31, 32, 38, 39, 50, 53, 93, 94, 95, 96,
                109, 110, 111, 115, 135, 2000, 2001};
        int[] numberFields = {13, 29, 30, 36, 37, 41, 42, 43, 49, 51, 52, 56, 57, 58, 59, 60,
                61, 62, 63, 64, 66, 67, 69, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 80, 81, 82,
                83, 84, 85, 86, 87, 88, 97, 98, 99, 100, 101, 102, 103, 104, 105, 106, 113, 114,
                116, 117, 118};
        Map<Integer, Object> values = new java.util.TreeMap<>();
        for (int index : stringFields) values.put(index, marker);
        for (int index : numberFields) values.put(index, zigzag(-999999));
        putDevice(values, 2, params, "device_brand", marker);
        putDevice(values, 3, params, "device_type", marker);
        putDevice(values, 6, params, "os_version", marker);
        putDevice(values, 7, params, "resolution", marker);
        putDevice(values, 9, params, "rom_version", marker);
        values.put(5, "Android");
        values.put(12, "Asia/Shanghai,8");
        values.put(8, number(params.get("dpi"), -999999));
        values.put(48, number(params.get("os_api"), -999999));

        Proto inner = new Proto();
        for (Map.Entry<Integer, Object> item : values.entrySet()) {
            if (item.getValue() instanceof Long) inner.varint(item.getKey(), (Long) item.getValue());
            else inner.bytes(item.getKey(), (String) item.getValue());
        }

        Proto payload = new Proto();
        if (token != null) payload.bytes(2, token);
        payload.bytes(1, inner.toByteArray());
        payload.bytes(3, "android");
        payload.bytes(4, SDK_VERSION);
        payload.varint(5, SDK_CODE);
        payload.bytes(6, params.get("aid"));
        payload.bytes(7, params.get("version_name"));
        payload.bytes(8, params.get("device_id"));
        payload.varint(11, zigzag(-999999));
        payload.varint(16, zigzag(-999999));
        payload.bytes(17, marker);
        return payload.toByteArray();
    }

    private static void putDevice(Map<Integer, Object> values, int index, Map<String, String> params,
                                  String key, String marker) {
        String value = params.get(key);
        if (value == null || value.isEmpty()) values.put(index, marker);
        else values.put(index, value);
    }

    private static long number(String value, long fallback) {
        if (value == null || value.isEmpty()) return fallback;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    static byte[] deviceProof(String deviceId) {
        Proto proto = new Proto();
        proto.varint(1, 2);
        proto.varint(2, 4);
        proto.bytes(3, "8662");
        proto.bytes(4, deviceId);
        proto.bytes(5, "Ai6svO3PyrwDOUSmO6ZcResxu");
        proto.bytes(6, "!noperm!");
        proto.varint(7, 1777775);
        proto.varint(8, 1777775);
        proto.varint(9, 6);
        proto.varint(10, 1777775);
        proto.bytes(11, "!notset!");
        proto.bytes(12, "Asia/Shanghai,8");
        proto.bytes(13, "zh_CN");
        proto.varint(14, 8);
        proto.fixed32(16, 255.24993896484375f);
        proto.fixed32(17, 35.58599090576172f);
        proto.fixed32(18, 3.467449188232422f);
        proto.fixed32(19, 3.467449188232422f);
        proto.fixed32(20, 255.1754913330078f);
        proto.fixed32(21, 42.17544174194336f);
        proto.bytes(22, "16");
        proto.varint(23, 82);
        proto.varint(24, 72);
        proto.varint(25, 3456776033270L);
        proto.varint(26, 3456776033270L);
        proto.varint(27, 3456776033270L);
        proto.varint(28, 3456776033274L);
        proto.varint(29, 1);
        proto.bytes(30, "25053RT47C");
        proto.bytes(31, "Redmi");
        proto.bytes(32, "25053RT47C");
        proto.bytes(33, "25053RT47C");
        proto.bytes(34, "Xiaomi");
        proto.bytes(35, "Redmi");
        proto.bytes(36, "Redmi");
        proto.varint(38, 62);
        return proto.toByteArray();
    }

    /** 把 device_proof 里与当前设备相关的字段换成本机 profile。 */
    static byte[] boundDeviceProof(Map<String, String> params) {
        byte[] base = deviceProof(params.get("device_id"));
        Map<Integer, String> replacements = new LinkedHashMap<>();
        replacements.put(3, params.get("aid"));
        replacements.put(4, params.get("device_id"));
        replacements.put(5, params.get("cdid"));
        replacements.put(22, params.get("os_version"));
        replacements.put(30, params.get("device_type"));
        replacements.put(31, params.get("device_brand"));
        replacements.put(32, params.get("device_type"));
        replacements.put(33, params.get("device_type"));
        replacements.put(34, params.get("device_brand"));
        replacements.put(35, params.get("device_brand"));
        replacements.put(36, params.get("device_brand"));
        Proto proto = new Proto();
        for (V5Codec.Field field : V5Codec.wireFields(base)) {
            String replacement = replacements.get(field.number);
            if (replacement != null) {
                proto.bytes(field.number, replacement);
            } else if (field.encoding == 0) {
                proto.varint(field.number, (Long) field.value);
            } else if (field.encoding == 2) {
                proto.rawBytes(field.number, (byte[]) field.value);
            } else if (field.encoding == 5) {
                byte[] raw = (byte[]) field.value;
                proto.fixed32(field.number, Float.intBitsToFloat(
                        (raw[0] & 0xFF) | ((raw[1] & 0xFF) << 8) | ((raw[2] & 0xFF) << 16) | ((raw[3] & 0xFF) << 24)));
            }
        }
        return proto.toByteArray();
    }

    static byte[] environment(Map<String, String> params, long milliseconds) {
        Proto env = new Proto();
        env.varint(1, 2);
        env.bytes(6, "v04.10.03.04-bugfix");
        env.varint(7, android.os.Process.myPid() * 2L);
        env.bytes(8, params.get("channel"));
        env.bytes(12, boundDeviceProof(params));
        env.bytes(14, params.get("version_name"));
        env.varint(15, 4228);
        env.varint(19, milliseconds * 2);
        return env.toByteArray();
    }

    static byte[] message(Map<String, String> params, V5Codec.ImageParts image, byte[] query,
                          byte[] proof, int seconds, long milliseconds, String token,
                          byte[] prefix) throws Exception {
        Proto counters = new Proto();
        counters.varint(1, 2);
        counters.varint(2, 1388734);
        counters.varint(3, 1388734);
        counters.varint(5, 1388734);
        String state = "{\"cmr\":16777216,\"cmr2\":16777216,\"vpn\":0,\"kd\":0,\"dyn\":\"\",\"do\":0,\"tk\":"
                + (token != null) + "}";
        int nonce = RANDOM.nextInt();
        Proto msg = new Proto();
        msg.rawBytes(1, image.frame);
        msg.varint(2, 10);
        msg.varint(3, (nonce & 0xFFFFFFFFL) * 2);
        msg.bytes(4, "8662");
        msg.bytes(5, params.get("device_id"));
        msg.bytes(6, "646637794");
        msg.bytes(7, params.get("version_name"));
        msg.bytes(8, SDK_VERSION);
        msg.varint(9, SDK_CODE * 2);
        msg.rawBytes(10, prefix);
        msg.varint(12, (seconds & 0xFFFFFFFFL) * 2);
        msg.rawBytes(13, proof);
        msg.rawBytes(14, head(V5Sign.sm3(query), 6));
        msg.bytes(15, counters.toByteArray());
        msg.bytes(16, token == null ? "" : token);
        msg.varint(17, (seconds & 0xFFFFFFFFL) * 2);
        msg.bytes(20, "none");
        msg.varint(21, 738);
        msg.bytes(23, environment(params, milliseconds));
        msg.bytes(24, state);
        return msg.toByteArray();
    }

    static Map<String, String> headers(Map<String, String> params, byte[] query, byte[] body,
                                       int seconds, String envelope, int nextLadon, byte[] prefix) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/octet-stream");
        headers.put("Accept", "*/*");
        headers.put("X-TT-Request-Tag", "t=0;n=0");
        headers.put("X-SS-DP", "8662");
        headers.put("X-Khronos", String.valueOf(seconds));
        headers.put("X-Argus", V5Cipher.base64Encode(V5Cipher.le32(seconds)));
        headers.put("X-Ladon", V5Cipher.base64Encode(bigEndian(nextLadon)));
        headers.put("X-Gorgon", V5Sign.gorgonV5(query, body, seconds,
                RANDOM.nextInt(1 << 16), new byte[]{prefix[0], prefix[1]}));
        headers.put("X-Helios", V5Ladon.ladonEncrypt(seconds, 646637794L, 8662L, randomBytes(4)));
        headers.put("X-Medusa", envelope);
        headers.put("X-SS-STUB", hex(V5Cipher.md5(body)).toUpperCase());
        headers.put("X-VC-Bdturing-SDK-Version", "4.0.3.cn");
        headers.put("X-TT-Trace-ID", "00-" + hex(randomBytes(16)) + "-" + hex(randomBytes(8)) + "-01");
        headers.put("User-Agent", "com.phoenix.read/74332 (Linux; U; Android "
                + value(params, "os_version") + "; zh_CN; " + value(params, "device_type")
                + "; Cronet/TTNetVersion:8d40f833_2026-03-03)");
        headers.put("Cookie", "install_id=" + value(params, "iid") + "; store-region-src=did");
        return headers;
    }

    static byte[] bigEndian(int value) {
        return new byte[]{(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    static byte[] head(byte[] data, int length) {
        byte[] out = new byte[length];
        System.arraycopy(data, 0, out, 0, length);
        return out;
    }

    static long zigzag(long value) {
        return (value << 1) ^ (value >> 63);
    }

    static byte[] randomBytes(int length) {
        byte[] out = new byte[length];
        RANDOM.nextBytes(out);
        return out;
    }

    static int randomInt(int bound) {
        return RANDOM.nextInt(bound);
    }

    static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte value : data) text.append(String.format("%02x", value));
        return text.toString();
    }

    /** 极简 protobuf 写入器（对齐桌面端 protobuf()，空字符串/空 bytes 不写出）。 */
    static final class Proto {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void varint(int field, long value) {
            writeVarint(((long) field << 3));
            writeVarint(value);
        }

        void bytes(int field, String value) {
            if (value == null || value.isEmpty()) return;
            bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        void bytes(int field, byte[] value) {
            if (value == null || value.length == 0) return;
            rawBytes(field, value);
        }

        void rawBytes(int field, byte[] value) {
            writeVarint(((long) field << 3) | 2);
            writeVarint(value.length);
            out.write(value, 0, value.length);
        }

        void fixed32(int field, float value) {
            writeVarint(((long) field << 3) | 5);
            int bits = Float.floatToIntBits(value);
            for (int i = 0; i < 4; i++) out.write((bits >>> (8 * i)) & 0xFF);
        }

        private void writeVarint(long value) {
            while ((value & ~0x7FL) != 0) {
                out.write((int) ((value & 0x7F) | 0x80));
                value >>>= 7;
            }
            out.write((int) value);
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }
}
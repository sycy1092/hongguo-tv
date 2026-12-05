package cn.hongguo.tv.account;

import org.json.JSONObject;

/**
 * 解析电脑版导出的登录码（URL-safe Base64 的 JSON）。
 *
 * 单独抽出来是为了能跑 JVM 单测：粘贴流程本身在真机上不好自动点。
 * 自带 Base64 编解码，不用 android.util.Base64（minSdk 24 下没有
 * java.util.Base64，而 android 的实现又不进 JVM 单测）。
 */
public final class LoginCode {

    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    private LoginCode() {}

    public static final class Session {
        public final String cookie, token, uid, name;

        Session(String cookie, String token, String uid, String name) {
            this.cookie = cookie == null ? "" : cookie;
            this.token = token == null ? "" : token;
            this.uid = uid == null ? "" : uid;
            this.name = name == null ? "" : name;
        }

        public boolean usable() {
            return !cookie.isEmpty() || !token.isEmpty();
        }
    }

    /** 解析；格式不对时抛 IllegalArgumentException。 */
    public static Session parse(String typed) {
        if (typed == null) throw new IllegalArgumentException("empty");
        String compact = typed.replaceAll("\\s+", "");
        if (compact.isEmpty()) throw new IllegalArgumentException("empty");
        byte[] raw = decode(compact);
        if (raw.length > 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B) {
            raw = gunzip(raw);
        }
        JSONObject data;
        try {
            data = new JSONObject(new String(raw, "UTF-8"));
        } catch (Exception error) {
            throw new IllegalArgumentException("json", error);
        }
        return new Session(data.optString("cookie", ""), data.optString("token", ""),
                data.optString("uid", ""), data.optString("name", ""));
    }

    /** 本机账号 -> 导出格式，桌面端导出脚本用的是同一套字段。 */
    static String encode(String cookie, String token, String uid, String name) {
        try {
            JSONObject data = new JSONObject();
            data.put("v", 1);
            data.put("cookie", cookie == null ? "" : cookie);
            data.put("token", token == null ? "" : token);
            data.put("uid", uid == null ? "" : uid);
            data.put("name", name == null ? "" : name);
            return encode(data.toString().getBytes("UTF-8"));
        } catch (Exception error) {
            throw new IllegalArgumentException(error);
        }
    }

    static String encode(byte[] raw) {
        StringBuilder out = new StringBuilder((raw.length * 4 + 2) / 3);
        int buffer = 0, bits = 0;
        for (byte b : raw) {
            buffer = (buffer << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 6) {
                bits -= 6;
                out.append(ALPHABET[(buffer >> bits) & 0x3F]);
                buffer &= (1 << bits) - 1;
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer << (6 - bits)) & 0x3F]);
        return out.toString();
    }

    /** 登录码是 gzip 过的（短一半），这里解回 JSON 字节。 */
    static byte[] gunzip(byte[] raw) {
        try {
            java.util.zip.GZIPInputStream stream =
                    new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw));
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(raw.length * 2);
            byte[] chunk = new byte[512];
            int read;
            while ((read = stream.read(chunk)) > 0) out.write(chunk, 0, read);
            stream.close();
            return out.toByteArray();
        } catch (Exception error) {
            throw new IllegalArgumentException("gzip", error);
        }
    }

    static byte[] decode(String text) {
        String input = text.replace('-', '+').replace('_', '/');
        // 这里按标准表还原：先换成标准字符再查表。
        int length = input.length();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(length * 3 / 4 + 3);
        int buffer = 0, bits = 0;
        for (int i = 0; i < length; i++) {
            char ch = input.charAt(i);
            if (ch == '=') break;
            int value = index(ch);
            if (value < 0) throw new IllegalArgumentException("char");
            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
                buffer &= (1 << bits) - 1;
            }
        }
        return out.toByteArray();
    }

    private static int index(char ch) {
        if (ch >= 'A' && ch <= 'Z') return ch - 'A';
        if (ch >= 'a' && ch <= 'z') return ch - 'a' + 26;
        if (ch >= '0' && ch <= '9') return ch - '0' + 52;
        if (ch == '+') return 62;
        if (ch == '/') return 63;
        return -1;
    }
}

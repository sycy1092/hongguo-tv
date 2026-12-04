package cn.hongguo.tv.v5;

/**
 * v5 签名原语：SM3、medusa selector/checksum、X-Gorgon 帧、digest 帧。
 *
 * 对应桌面端 phone_account_medusa_digest（selector/checksum）、
 * phone_playback_digest_v5.digest_v5、phone_playback_signing_v5.gorgon_v5 和
 * vendor/XGorgon.py。SDK 的 16 字节核心由调用方注入（真机走 nativeDigest）。
 */
public final class V5Sign {

    /** SDK digest 核心：返回 16 字节前缀。 */
    public interface Core {
        byte[] digest(byte[] payload, int selector, long seconds);
    }

    private V5Sign() {}

    // ------------------------------------------------------------------ SM3

    private static final int[] IV = {
            0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600,
            0xA96F30BC, 0x163138AA, 0xE38DEE4D, 0xB0FB0E4E
    };

    public static byte[] sm3(byte[] data) {
        int length = data.length;
        int blockCount = ((length + 8) / 64) + 1;
        byte[] padded = new byte[blockCount * 64];
        System.arraycopy(data, 0, padded, 0, length);
        padded[length] = (byte) 0x80;
        long bits = (long) length * 8;
        for (int i = 0; i < 8; i++) {
            padded[padded.length - 1 - i] = (byte) ((bits >>> (8 * i)) & 0xFF);
        }
        int[] v = IV.clone();
        int[] w = new int[68];
        int[] w1 = new int[64];
        for (int block = 0; block < blockCount; block++) {
            int offset = block * 64;
            for (int i = 0; i < 16; i++) {
                w[i] = ((padded[offset + i * 4] & 0xFF) << 24)
                        | ((padded[offset + i * 4 + 1] & 0xFF) << 16)
                        | ((padded[offset + i * 4 + 2] & 0xFF) << 8)
                        | (padded[offset + i * 4 + 3] & 0xFF);
            }
            for (int i = 16; i < 68; i++) {
                w[i] = p1(w[i - 16] ^ w[i - 9] ^ rotate(w[i - 3], 15))
                        ^ rotate(w[i - 13], 7) ^ w[i - 6];
            }
            for (int i = 0; i < 64; i++) w1[i] = w[i] ^ w[i + 4];

            int a = v[0], b = v[1], c = v[2], d = v[3];
            int e = v[4], f = v[5], g = v[6], h = v[7];
            for (int j = 0; j < 64; j++) {
                int t = j < 16 ? 0x79CC4519 : 0x7A879D8A;
                int ss1 = rotate(rotate(a, 12) + e + rotate(t, j), 7);
                int ss2 = ss1 ^ rotate(a, 12);
                int ff = j < 16 ? (a ^ b ^ c) : ((a & b) | (a & c) | (b & c));
                int gg = j < 16 ? (e ^ f ^ g) : ((e & f) | (~e & g));
                int tt1 = ff + d + ss2 + w1[j];
                int tt2 = gg + h + ss1 + w[j];
                d = c;
                c = rotate(b, 9);
                b = a;
                a = tt1;
                h = g;
                g = rotate(f, 19);
                f = e;
                e = p0(tt2);
            }
            v[0] ^= a; v[1] ^= b; v[2] ^= c; v[3] ^= d;
            v[4] ^= e; v[5] ^= f; v[6] ^= g; v[7] ^= h;
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[i * 4] = (byte) ((v[i] >>> 24) & 0xFF);
            out[i * 4 + 1] = (byte) ((v[i] >>> 16) & 0xFF);
            out[i * 4 + 2] = (byte) ((v[i] >>> 8) & 0xFF);
            out[i * 4 + 3] = (byte) (v[i] & 0xFF);
        }
        return out;
    }

    private static int rotate(int value, int bits) {
        int shift = bits % 32;
        return Integer.rotateLeft(value, shift);
    }

    private static int p0(int value) {
        return value ^ rotate(value, 9) ^ rotate(value, 17);
    }

    private static int p1(int value) {
        return value ^ rotate(value, 15) ^ rotate(value, 23);
    }

    // --------------------------------------------------- selector / checksum

    public static int selector(byte[] queryDigest, byte[] bodyDigest, long seconds) {
        int value = 0x20230928;
        byte[] time = new byte[4];
        for (int i = 0; i < 4; i++) time[i] = (byte) ((seconds >>> (8 * i)) & 0xFF);
        for (byte[] part : new byte[][]{queryDigest, bodyDigest, time}) {
            for (int index = 0; index < part.length; index++) {
                int by = part[index] & 0xFF;
                if (index % 2 == 1) {
                    value = ~(value ^ (value >>> 7) ^ ((value << 12) | by));
                } else {
                    value = value ^ (value >>> 4) ^ (value << 6) ^ by;
                }
            }
        }
        return value;
    }

    public static int checksum(byte[] value) {
        int result = 0x20220420;
        for (int index = 0; index < 12 && index < value.length; index++) {
            int by = value[index] & 0xFF;
            if (index % 2 == 1) {
                result = result ^ (result >>> 5) ^ ~((result << 11) | by);
            } else {
                result = result ^ (result >>> 3) ^ (result << 7) ^ by;
            }
        }
        return (result | 4) ^ 0x01000000;
    }

    // --------------------------------------------------------------- digest

    /** digest_v5：SM3(query) + MD5(body) + 秒 → selector → SDK 核心 16B → 追加校验。 */
    public static byte[] digestV5(byte[] query, byte[] body, long seconds, Core core) throws Exception {
        byte[] queryDigest = sm3(query);
        byte[] bodyDigest = body != null && body.length > 0
                ? md5(body) : new byte[16];
        int mode = selector(queryDigest, bodyDigest, seconds) & 15;
        byte[] payload = new byte[queryDigest.length + bodyDigest.length + 4];
        System.arraycopy(queryDigest, 0, payload, 0, queryDigest.length);
        System.arraycopy(bodyDigest, 0, payload, queryDigest.length, bodyDigest.length);
        for (int i = 0; i < 4; i++) {
            payload[queryDigest.length + bodyDigest.length + i] = (byte) ((seconds >>> (8 * i)) & 0xFF);
        }
        byte[] prefix = core.digest(payload, mode, seconds);
        if (prefix == null || prefix.length < 16) {
            throw new IllegalArgumentException("invalid-sdk-core-result");
        }
        byte[] out = new byte[20];
        System.arraycopy(prefix, 0, out, 0, 16);
        int check = checksum(prefix) | 0x20;
        for (int i = 0; i < 4; i++) out[16 + i] = (byte) ((check >>> (8 * i)) & 0xFF);
        return out;
    }

    // --------------------------------------------------------------- gorgon

    public static String gorgonV5(byte[] query, byte[] body, long seconds, int nonce, byte[] flags) {
        byte[] queryHash = new byte[4];
        System.arraycopy(md5Unchecked(query), 0, queryHash, 0, 4);
        byte[] bodyHash = body != null && body.length > 0 ? md5Unchecked(body) : new byte[16];
        byte[] payload = new byte[20];
        System.arraycopy(queryHash, 0, payload, 0, 4);
        System.arraycopy(bodyHash, 0, payload, 4, 4);
        System.arraycopy(new byte[]{0x00, 0x03, 0x0A, 0x04}, 0, payload, 12, 4);
        for (int i = 0; i < 4; i++) payload[16 + i] = (byte) ((seconds >>> (24 - 8 * i)) & 0xFF);

        byte[] key = new byte[]{
                (byte) 0x4A, flags[0], (byte) 0x16, (byte) (nonce >>> 8),
                (byte) 0x47, (byte) 0x6C, flags[1], (byte) (nonce & 0xFF)
        };
        byte[] encrypted = V5Codec.rc4(key, payload);
        int[] transformed = gorgonHandle(encrypted);
        byte[] frame = new byte[6 + transformed.length];
        frame[0] = (byte) 0x84;
        frame[1] = (byte) 0x04;
        frame[2] = (byte) (nonce & 0xFF);
        frame[3] = (byte) ((nonce >>> 8) & 0xFF);
        frame[4] = flags[0];
        frame[5] = flags[1];
        for (int i = 0; i < transformed.length; i++) frame[6 + i] = (byte) transformed[i];
        return hex(frame);
    }

    private static final int[] GORGON_HEX = {30, 64, 224, 217, 147, 69, 0, 180};

    /** XGorgon 的 __handle：只做逐字节变换，gorgon_v5 不经过 KSA/initialize。 */
    private static int[] gorgonHandle(byte[] input) {
        int length = 20;
        int[] values = new int[length];
        for (int i = 0; i < length; i++) values[i] = input[i] & 0xFF;
        for (int i = 0; i < length; i++) {
            int a = values[i];
            int b = reverse(a);
            int c = values[(i + 1) % length];
            int d = b ^ c;
            int e = rbit(d);
            int f = e ^ length;
            values[i] = (~f) & 0xFF;
        }
        return values;
    }
    private static int reverse(int value) {
        String text = Integer.toHexString(value);
        if (text.length() < 2) text = "0" + text;
        if (text.length() > 2) text = text.substring(text.length() - 2);
        return Integer.parseInt(text.substring(1) + text.charAt(0), 16);
    }

    private static int rbit(int value) {
        String text = Integer.toBinaryString(value);
        while (text.length() < 8) text = "0" + text;
        if (text.length() > 8) text = text.substring(text.length() - 8);
        StringBuilder reversed = new StringBuilder(8);
        for (int i = 7; i >= 0; i--) reversed.append(text.charAt(i));
        return Integer.parseInt(reversed.toString(), 2);
    }

    // --------------------------------------------------------------- 工具

    private static byte[] md5(byte[] data) throws Exception {
        return java.security.MessageDigest.getInstance("MD5").digest(data);
    }

    private static byte[] md5Unchecked(byte[] data) {
        try {
            return md5(data);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte b : data) text.append(String.format("%02x", b));
        return text.toString();
    }
}
package cn.hongguo.tv.v5;

/**
 * v5 medusa 信封：替换表分组密码 + 位采样封装。
 *
 * 对应桌面端 phone_account_medusa_cipher（derive_scramble_key / scramble）、
 * phone_playback_medusa_v5（V5BlockCipher / compact_cipher_v5 / envelope_v5）。
 * 替代表由调用方从 SDK 镜像里取（readSdkImage().substitutions）。
 */
public final class V5Cipher {

    private static final int[] ROUND_CONSTANTS = {
            0xBBB5DE72, 0xD4638D5B, 0x92A5F73B, 0x89F8A1C9
    };
    private static final int[][] ROW_ORDERS = {
            {2, 0, 3, 1}, {1, 3, 2, 0}, {3, 2, 1, 0}, {2, 3, 1, 0}
    };
    private static final int[][] LAST_COLUMN = {
            {15, 7, 3, 11}, {11, 3, 15, 7}, {3, 15, 11, 7}, {15, 3, 11, 7}
    };
    private static final int[] SOURCE_BITS = {6, 5, 3, 4, 2, 7, 1, 0};
    private static final int[] PACKED_BITS = {1, 7, 3, 6, 2, 0, 4, 5};

    private V5Cipher() {}

    // ------------------------------------------------------------ 密钥派生

    public static byte[][] deriveScrambleKey(byte[] seed, int nonce) {
        byte[] time = le32(nonce);
        byte[] material = new byte[seed.length * 2 + 4];
        System.arraycopy(seed, 0, material, 0, seed.length);
        System.arraycopy(time, 0, material, seed.length, 4);
        System.arraycopy(seed, 0, material, seed.length + 4, seed.length);
        byte[] digest = V5Sign.sm3(material);
        int by = (nonce >>> 16) & 0xFF;
        int mixed = ((((nonce >>> 5) & 0x7F800) | (nonce >>> 24)) ^ (by >>> 5) ^ by);
        int mask = ~mixed;
        return new byte[][]{digest, le32(mask)};
    }

    public static byte[] scramble(byte[] payload, byte[] key) {
        if (payload.length < 4 || key.length != 32) {
            throw new IllegalArgumentException("invalid-scramble-input");
        }
        byte[] transformed = new byte[payload.length];
        for (int index = 0; index < payload.length; index++) {
            int slot = (index % 8) * 4;
            int a = key[slot] & 0xFF;
            int b = key[slot + 1] & 0xFF;
            int middle = rotateByte((~(rotateByte(payload[index] & 0xFF, 4) + a)) ^ b, 3);
            transformed[index] = (byte) (~((middle + b) ^ a) & 0xFF);
        }
        byte[] out = reverse(transformed);
        int originalFirst = out[0] & 0xFF;
        int edge = (out[out.length - 1] ^ out[out.length - 2]) & 0xFF;
        out[0] = (byte) ((out[0] + (~edge & 0xFF)) & 0xFF);
        out[1] = (byte) ((out[1] + ((out[out.length - 1] ^ out[0] ^ 0xFE) & 0xFF)) & 0xFF);
        out[2] = (byte) ((out[2] + (((edge - originalFirst) & 0xFF) ^ rotateByte(out[1] & 0xFF, 3) ^ 2)) & 0xFF);
        for (int index = 3; index < out.length - 1; index++) {
            out[index] = (byte) ((out[index] + (~((out[index - 2] ^ rotateByte(out[index - 1] & 0xFF, 3) ^ index)) & 0xFF)) & 0xFF);
        }
        out[out.length - 1] ^= out[out.length - 2];
        int sum = 0;
        for (int index = 1; index < out.length; index++) sum += out[index] & 0xFF;
        out[0] = (byte) (((out[0] ^ out[1]) + sum) & 0xFF);
        return out;
    }

    // ------------------------------------------------------------ 分组密码

    static final class BlockCipher {
        private final byte[] box;
        private final int[] rows;
        private final int[] shift;
        private final byte[][] keys = new byte[3][];

        BlockCipher(byte[] key, byte[] substitution, int variant) {
            if (key == null || key.length != 16) throw new IllegalArgumentException("invalid-wire-key");
            if (variant < 0 || variant > 3) throw new IllegalArgumentException("invalid-wire-variant");
            if (substitution == null || substitution.length != 256) {
                throw new IllegalArgumentException("invalid-substitution-table");
            }
            this.box = substitution;
            this.rows = ROW_ORDERS[variant];
            this.shift = new int[16];
            for (int index = 0; index < 16; index++) {
                shift[index] = index % 4 == 3
                        ? LAST_COLUMN[variant][index / 4]
                        : (index + new int[]{0, 8, 12}[index % 4]) % 16;
            }
            int constant = ROUND_CONSTANTS[variant];
            byte[] initial = new byte[16];
            byte[] constantBytes = le32(constant);
            for (int i = 0; i < 16; i++) initial[i] = (byte) (key[i] ^ constantBytes[i % 4]);
            byte[][] words = new byte[12][];
            for (int i = 0; i < 4; i++) {
                words[i] = new byte[4];
                System.arraycopy(initial, i * 4, words[i], 0, 4);
            }
            for (int index = 4; index < 12; index++) {
                byte[] previous = words[index - 1].clone();
                if (index % 4 == 0) {
                    byte[] rotated = new byte[]{previous[1], previous[2], previous[3], previous[0]};
                    for (int i = 0; i < 4; i++) rotated[i] = box[rotated[i] & 0xFF];
                    int roundByte = (constant >>> ((2 * index) & 24)) & 0xFF;
                    rotated[0] = (byte) (rotated[0] ^ roundByte);
                    previous = rotated;
                }
                words[index] = xor(words[index - 4], previous);
            }
            for (int group = 0; group < 3; group++) {
                keys[group] = new byte[16];
                for (int word = 0; word < 4; word++) {
                    System.arraycopy(words[group * 4 + word], 0, keys[group], word * 4, 4);
                }
            }
        }

        private byte[] addKey(byte[] state, byte[] key) {
            byte[] out = new byte[16];
            for (int row = 0; row < 4; row++) {
                for (int col = 0; col < 4; col++) {
                    out[row * 4 + col] = (byte) (state[row * 4 + col] ^ key[row * 4 + rows[col]]);
                }
            }
            return out;
        }

        byte[] block(byte[] block) {
            if (block.length != 16) throw new IllegalArgumentException("invalid-block");
            byte[] state = addKey(block, keys[0]);
            for (int step = 1; step <= 2; step++) {
                byte[] sub = new byte[16];
                for (int i = 0; i < 16; i++) sub[i] = box[state[i] & 0xFF];
                byte[] reordered = new byte[16];
                int cursor = 0;
                for (int rowOrder : rows) {
                    System.arraycopy(sub, rowOrder * 4, reordered, cursor, 4);
                    cursor += 4;
                }
                byte[] shifted = new byte[16];
                for (int i = 0; i < 16; i++) shifted[i] = reordered[shift[i]];
                state = shifted;
                if (step == 1) {
                    byte[] mixed = new byte[16];
                    for (int row = 0; row < 4; row++) {
                        for (int col = 0; col < 4; col++) {
                            mixed[row * 4 + col] = state[row * 4 + rows[col]];
                        }
                    }
                    byte[] output = new byte[16];
                    for (int col = 0; col < 4; col++) {
                        int c0 = mixed[col] & 0xFF;
                        int c1 = mixed[4 + col] & 0xFF;
                        int c2 = mixed[8 + col] & 0xFF;
                        int c3 = mixed[12 + col] & 0xFF;
                        int total = c0 ^ c1 ^ c2 ^ c3;
                        int[] column = {c0, c1, c2, c3};
                        for (int row = 0; row < 4; row++) {
                            output[row * 4 + col] = (byte) (column[row] ^ total
                                    ^ twice(column[row] ^ column[(row + 1) % 4]));
                        }
                    }
                    state = output;
                }
                state = addKey(state, keys[step]);
            }
            return xor(state, keys[1]);
        }
    }

    public static byte[] compactCipherV5(byte[] payload, int seconds, byte[] keyMaterial,
                                         byte[] substitutions) {
        if (payload == null || payload.length < 248) {
            throw new IllegalArgumentException("invalid-wire-payload");
        }
        if (keyMaterial == null || keyMaterial.length != 32) {
            throw new IllegalArgumentException("invalid-wire-key-material");
        }
        if (substitutions == null || substitutions.length != 1024) {
            throw new IllegalArgumentException("invalid-substitution-tables");
        }
        byte[] sampled = new byte[32];
        for (int group = 0; group < 31; group++) {
            int value = 0;
            for (int bit = 0; bit < 8; bit++) {
                int source = (payload[group * 8 + bit] >>> SOURCE_BITS[bit]) & 1;
                value |= source << PACKED_BITS[bit];
            }
            sampled[group] = (byte) value;
        }
        sampled[31] = 0x01;
        int variant = seconds & 3;
        byte[] substitution = new byte[256];
        System.arraycopy(substitutions, variant * 256, substitution, 0, 256);
        BlockCipher cipher = new BlockCipher(md5(slice(keyMaterial, 0, 16)), substitution, variant);
        byte[] first = cipher.block(xor(slice(sampled, 0, 16), md5(slice(keyMaterial, 16, 16))));
        byte[] second = cipher.block(xor(slice(sampled, 16, 16), first));
        byte[] out = new byte[32];
        System.arraycopy(first, 0, out, 0, 16);
        System.arraycopy(second, 0, out, 16, 16);
        return out;
    }

    /** medusa 信封，返回 base64 的 X-Medusa 头值。 */
    public static String envelopeV5(byte[] proto, byte[] queryDigest, byte[] bodyProof, int seconds,
                                    int keyNonce, int frameNonce, byte[] seed, byte[] frame,
                                    byte[] prefix, byte[] substitutions) {
        if (queryDigest.length != 32 || bodyProof.length != 20 || seed.length != 32
                || frame.length != 16 || prefix.length != 8 || substitutions.length != 1024) {
            throw new IllegalArgumentException("invalid-wire-component");
        }
        byte[][] derived = deriveScrambleKey(seed, keyNonce);
        byte[] key = derived[0];
        byte[] mask = derived[1];
        byte[] scrambled = scramble(proto, key);
        byte[] mixedSource = new byte[prefix.length + scrambled.length];
        System.arraycopy(prefix, 0, mixedSource, 0, prefix.length);
        System.arraycopy(scrambled, 0, mixedSource, prefix.length, scrambled.length);
        byte[] mixed = reverse(mixedSource);
        for (int index = 0; index < mixed.length; index++) {
            mixed[index] = (byte) (mixed[index] ^ mask[(~index) & 3]);
        }
        int flags = 0x18000001 | ((queryDigest[0] & 63) << 14) | ((bodyProof[0] & 63) << 8);
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        buffer.write(0xCA);
        buffer.write(le32(frameNonce), 0, 4);
        buffer.write(le32(flags), 0, 4);
        buffer.write(mixed, 0, mixed.length);
        buffer.write(le16(keyNonce >>> 16), 0, 2);
        byte[] payload = buffer.toByteArray();
        byte[] encrypted = compactCipherV5(payload, seconds, seed, substitutions);
        for (int group = 0; group < 31; group++) {
            for (int offset = 0; offset < 8; offset++) {
                int index = group * 8 + offset;
                int bit = (encrypted[group] >>> PACKED_BITS[offset]) & 1;
                payload[index] = (byte) ((payload[index] & ~(1 << SOURCE_BITS[offset]))
                        | (bit << SOURCE_BITS[offset]));
            }
        }
        byte[] header = new byte[20];
        byte[] secondsBytes = le32(seconds);
        byte[] xorSeconds = new byte[16];
        for (int i = 0; i < 16; i++) xorSeconds[i] = (byte) (frame[i] ^ secondsBytes[i % 4]);
        System.arraycopy(le32(seconds ^ 5), 0, header, 0, 4);
        System.arraycopy(xorSeconds, 0, header, 4, 16);
        ByteArrayOut out = new ByteArrayOut();
        out.write(header);
        out.write(le16(keyNonce & 0xFFFF));
        out.write(new byte[]{0x00, 0x01});
        out.write(new byte[]{encrypted[encrypted.length - 1]});
        out.write(payload);
        return base64Encode(out.toByteArray());
    }

    private static final class ByteArrayOut {
        private final java.io.ByteArrayOutputStream stream = new java.io.ByteArrayOutputStream();
        void write(byte[] value) { stream.write(value, 0, value.length); }
        byte[] toByteArray() { return stream.toByteArray(); }
    }

    static String base64Encode(byte[] data) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            text.append(alphabet.charAt(b0 >> 2));
            text.append(alphabet.charAt(((b0 & 3) << 4) | (b1 >> 4)));
            text.append(i + 1 < data.length ? alphabet.charAt(((b1 & 15) << 2) | (b2 >> 6)) : '=');
            text.append(i + 2 < data.length ? alphabet.charAt(b2 & 63) : '=');
        }
        return text.toString();
    }

    // --------------------------------------------------------------- 工具

    static int rotateByte(int value, int bits) {
        value &= 0xFF;
        return ((value << bits) | (value >>> (8 - bits))) & 0xFF;
    }

    static int twice(int value) {
        return ((value << 1) ^ ((value & 128) != 0 ? 0x11B : 0)) & 0xFF;
    }

    static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++) out[i] = (byte) (a[i] ^ b[i]);
        return out;
    }

    static byte[] reverse(byte[] data) {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) out[i] = data[data.length - 1 - i];
        return out;
    }

    static byte[] le32(int value) {
        return new byte[]{(byte) value, (byte) (value >>> 8), (byte) (value >>> 16), (byte) (value >>> 24)};
    }

    static byte[] le16(int value) {
        return new byte[]{(byte) value, (byte) (value >>> 8)};
    }

    static byte[] md5(byte[] data) {
        try {
            return java.security.MessageDigest.getInstance("MD5").digest(data);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    static byte[] slice(byte[] data, int offset, int length) {
        byte[] out = new byte[length];
        System.arraycopy(data, offset, out, 0, length);
        return out;
    }
}

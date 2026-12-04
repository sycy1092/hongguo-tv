package cn.hongguo.tv.v5;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * SDK v5 的线格式编解码（桌面端 phone_sdk_materials_v5 / phone_sdk_exchange_v5 的 Java 版）。
 *
 * 全部是纯算法：AES、XTEA 变体、CRC16-CCITT、zlib、protobuf wire。没有任何 IO，
 * 方便用桌面端抓的向量做 JVM 单测（见 V5CodecTest）。
 */
public final class V5Codec {

    private static final long MASK = 0xFFFFFFFFL;
    private static final long DELTA = 0x9E3779B9L;
    private static final int MAX_PLAIN = 65536;

    private V5Codec() {}

    // ------------------------------------------------------------------ 素材

    public static final class Materials {
        public final byte[] signingKey;
        public final byte[] exchangeKey;
        public Materials(byte[] signingKey, byte[] exchangeKey) {
            this.signingKey = signingKey;
            this.exchangeKey = exchangeKey;
        }
    }

    public static final class ImageParts {
        public final byte[] frame;
        public final byte[] substitutions;
        public final byte[] exchangeInnerKey;
        public final String unavailable;
        ImageParts(byte[] frame, byte[] substitutions, byte[] inner, String unavailable) {
            this.frame = frame;
            this.substitutions = substitutions;
            this.exchangeInnerKey = inner;
            this.unavailable = unavailable;
        }
    }

    /** 从 4501136 字节的 SDK 镜像里切出 frame / 替代表 / 交换内层密钥。 */
    public static ImageParts readSdkImage(byte[] image) {
        if (image == null || image.length != 4501136) {
            throw new IllegalArgumentException("unsupported-original-sdk-image");
        }
        byte[] inner = new byte[16];
        System.arraycopy(image, 0x66690, inner, 0, 8);
        for (int i = 0; i < 8; i++) {
            inner[8 + i] = (byte) (image[0x9d08c + i] ^ image[0x9d118 + i]);
        }
        byte[] frame = slice(image, 0x665f0, 16);
        byte[] substitutions = slice(image, 0xffcf9, 0x1000f9 - 0xffcf9);
        String unavailable = new String(slice(image, 0x66c44, 8), java.nio.charset.StandardCharsets.US_ASCII);
        return new ImageParts(frame, substitutions, inner, unavailable);
    }

    /** 解 304 字节的 sdk-app-config.encoded，得到 sign_key / common_key（各 32 字节）。 */
    public static Materials decodeAppConfig(byte[] encoded, String appId) throws Exception {
        if (encoded == null || encoded.length != 304) {
            throw new IllegalArgumentException("invalid-sdk-config-size");
        }
        byte[] raw = base64Decode(encoded);
        if (raw.length != 228) throw new IllegalArgumentException("invalid-sdk-config-frame");
        byte[] application = appId.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] nonce = slice(raw, 0, 4);
        byte[] wrappingKey = md5(concat(application, nonce, application));
        Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(wrappingKey, "AES"));
        byte[] plaintext = aes.doFinal(slice(raw, 4, raw.length - 4));
        int padding = plaintext[plaintext.length - 1] & 0xFF;
        if (padding < 1 || padding > 16) throw new IllegalArgumentException("invalid-sdk-config-padding");
        for (int i = 0; i < padding; i++) {
            if ((plaintext[plaintext.length - 1 - i] & 0xFF) != padding) {
                throw new IllegalArgumentException("invalid-sdk-config-padding");
            }
        }
        plaintext = slice(plaintext, 0, plaintext.length - padding);
        if (plaintext.length < 9) throw new IllegalArgumentException("invalid-sdk-config-payload");
        byte[] head = slice(plaintext, 0, 4);
        byte[] tail = slice(plaintext, plaintext.length - 4, 4);
        int mask = 0;
        for (byte b : nonce) mask ^= b & 0xFF;
        for (byte b : head) mask ^= b & 0xFF;
        for (byte b : tail) mask ^= b & 0xFF;
        byte[] streamKey = sha1(concat(head, application, nonce));
        byte[] payload = rc4(streamKey, slice(plaintext, 4, plaintext.length - 8));
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (payload[i] ^ mask);
        reverse(payload);
        return keyEntries(payload);
    }

    private static Materials keyEntries(byte[] message) {
        Map<String, byte[]> found = new LinkedHashMap<>();
        for (Field field : wireFields(message)) {
            if (field.number != 8) continue;
            if (field.encoding != 2) throw new IllegalArgumentException("invalid-sdk-key-entry");
            String name = null;
            byte[] value = null;
            for (Field inner : wireFields((byte[]) field.value)) {
                if (inner.number == 1 && inner.encoding == 2 && name == null) {
                    name = new String((byte[]) inner.value, java.nio.charset.StandardCharsets.US_ASCII);
                } else if (inner.number == 2 && inner.encoding == 2 && value == null) {
                    value = base64Decode((byte[]) inner.value);
                } else {
                    throw new IllegalArgumentException("invalid-sdk-key-entry");
                }
            }
            if (name == null || value == null || value.length != 32) {
                throw new IllegalArgumentException("invalid-sdk-key-size");
            }
            if (!"sign_key".equals(name) && !"common_key".equals(name)) {
                throw new IllegalArgumentException("unexpected-sdk-key-entry");
            }
            found.put(name, value);
        }
        if (found.size() != 2) throw new IllegalArgumentException("missing-sdk-key-entry");
        return new Materials(found.get("sign_key"), found.get("common_key"));
    }

    // ------------------------------------------------------------------ XTEA

    public static byte[] xteaChain(byte[] data, byte[] key, byte[] nonce, boolean decrypt) {
        if (data == null || data.length == 0 || data.length % 8 != 0 || data.length > MAX_PLAIN * 2) {
            throw new IllegalArgumentException("invalid-xtea-blocks");
        }
        if (key == null || key.length != 16 || nonce == null || nonce.length != 4) {
            throw new IllegalArgumentException("invalid-xtea-materials");
        }
        long[] keyWords = new long[4];
        for (int i = 0; i < 4; i++) {
            keyWords[i] = readIntBE(key, i * 4) & MASK;
        }
        long nonceValue = (nonce[0] & 0xFFL) | ((nonce[1] & 0xFFL) << 8)
                | ((nonce[2] & 0xFFL) << 16) | ((nonce[3] & 0xFFL) << 24);
        int cycles = 32 + 8 * (int) (nonceValue % 5);

        byte[] previous = new byte[8];
        System.arraycopy(nonce, 0, previous, 0, 4);
        writeIntLE(previous, 4, 0x20200427);
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        for (int offset = 0; offset < data.length; offset += 8) {
            byte[] source = slice(data, offset, 8);
            byte[] block = new byte[8];
            for (int i = 0; i < 8; i++) {
                block[i] = (byte) ((decrypt ? source[i] : (source[i] ^ previous[i])) & 0xFF);
            }
            long left = readIntBE(block, 0) & MASK;
            long right = readIntBE(block, 4) & MASK;
            long[] words = new long[]{left, right};
            int steps = cycles * 2;
            for (int step = 0; step < steps; step++) {
                int index = decrypt ? steps - 1 - step : step;
                int target = index & 1;
                long total = (((index + 1L) / 2L) * DELTA) & MASK;
                long other = words[1 - target];
                int keyIndex = (int) ((total >>> (11 * target)) & 3);
                long mix = ((((other << 4) ^ (other >>> 5)) + other) & MASK)
                        ^ ((total + keyWords[keyIndex]) & MASK);
                words[target] = (words[target] + (decrypt ? -mix : mix)) & MASK;
            }
            byte[] transformed = new byte[8];
            writeIntBE(transformed, 0, words[0]);
            writeIntBE(transformed, 4, words[1]);
            for (int i = 0; i < 8; i++) {
                out.write((decrypt ? (transformed[i] ^ previous[i]) : transformed[i]) & 0xFF);
            }
            previous = decrypt ? source : transformed;
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ 载荷

    public static byte[] encryptPayload(byte[] plaintext, byte[] common, byte[] inner,
                                        byte[] nonce, int entropyByte) throws Exception {
        if (plaintext == null || plaintext.length > MAX_PLAIN) {
            throw new IllegalArgumentException("invalid-sdk-plaintext");
        }
        byte[] container = new byte[4 + 0];
        byte[] compressed = deflate(plaintext);
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        writeIntLE(head, plaintext.length);
        head.write(compressed);
        container = head.toByteArray();

        int extra = (8 - container.length % 8) % 8;
        int position = 1 + Math.floorMod(extra - 1, 4);
        byte[] frame = new byte[container.length + 8 + extra];
        frame[0] = (byte) ((entropyByte & 0xF8) | extra);
        System.arraycopy(container, 0, frame, position, container.length);
        int crcOffset = position >= 3 ? 1 : position + container.length;
        int crc = crc16(container);
        frame[crcOffset] = (byte) ((crc >>> 8) & 0xFF);
        frame[crcOffset + 1] = (byte) (crc & 0xFF);

        byte[] encrypted = xteaChain(frame, inner, nonce, false);
        byte[] wrapped = new byte[encrypted.length + 5];
        wrapped[0] = (byte) (encrypted[0] ^ 3);
        System.arraycopy(encrypted, 0, wrapped, 1, encrypted.length);
        System.arraycopy(nonce, 0, wrapped, encrypted.length + 1, 4);
        return aesCbc(true, common, plainPad(wrapped));
    }

    public static byte[] decryptPayload(byte[] ciphertext, byte[] common, byte[] inner,
                                        boolean responseFrame) throws Exception {
        if (ciphertext == null || ciphertext.length == 0 || ciphertext.length % 16 != 0
                || ciphertext.length > MAX_PLAIN * 2) {
            throw new IllegalArgumentException("invalid-sdk-ciphertext");
        }
        byte[] wrapped = unpad(aesCbc(false, common, ciphertext));
        if (wrapped.length < 13 || (wrapped.length - 5) % 8 != 0 || (wrapped[0] ^ wrapped[1]) != 3) {
            throw new IllegalArgumentException("invalid-sdk-outer-frame");
        }
        byte[] nonce = slice(wrapped, wrapped.length - 4, 4);
        byte[] frame = xteaChain(slice(wrapped, 1, wrapped.length - 5), inner, nonce, true);
        int extra = frame[0] & 7;
        int length = frame.length - 8 - extra;
        int position = 1 + Math.floorMod(extra - 1, 4);
        if (length < 4) throw new IllegalArgumentException("invalid-sdk-inner-frame");
        byte[] container = slice(frame, position, length);
        int crcOffset = position >= 3 ? 1 : position + length;
        int expected = crc16(container);
        int actual = ((frame[crcOffset] & 0xFF) << 8) | (frame[crcOffset + 1] & 0xFF);
        if (!responseFrame && expected != actual) {
            throw new IllegalArgumentException("invalid-sdk-inner-checksum");
        }
        int size = (container[0] & 0xFF) | ((container[1] & 0xFF) << 8)
                | ((container[2] & 0xFF) << 16) | ((container[3] & 0xFF) << 24);
        if (size > MAX_PLAIN) throw new IllegalArgumentException("sdk-response-too-large");
        byte[] inflated = inflate(slice(container, 4, container.length - 4));
        if (inflated.length != size) throw new IllegalArgumentException("invalid-sdk-decoded-size");
        return inflated;
    }

    public static byte[] exchangeRequest(byte[] plaintext, long milliseconds, byte[] common,
                                         byte[] inner, byte[] nonce, int entropyByte) throws Exception {
        byte[] ciphertext = encryptPayload(plaintext, common, inner, nonce, entropyByte);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(protobufVarint(1, 0x20200422L * 2));
        body.write(protobufVarint(2, 2));
        body.write(protobufVarint(3, 2));
        body.write(protobufBytes(4, ciphertext));
        body.write(protobufVarint(5, milliseconds * 2));
        return body.toByteArray();
    }

    /** 解析交换响应：返回 {token, status}，失败抛异常。 */
    public static String[] exchangeResponse(byte[] packet, byte[] common, byte[] inner) throws Exception {
        Map<Integer, Object> fields = new LinkedHashMap<>();
        for (Field field : wireFields(packet)) {
            if (field.number == 1 || field.number == 2) {
                if (field.encoding != 0) throw new IllegalArgumentException("invalid-sdk-response-header");
                fields.put(field.number, field.value);
            } else if (field.number == 3) {
                if (field.encoding != 0) throw new IllegalArgumentException("invalid-sdk-response-status");
                fields.put(3, field.value);
            } else if (field.number == 6) {
                if (field.encoding != 2) throw new IllegalArgumentException("invalid-sdk-response-ciphertext");
                fields.put(6, field.value);
            }
        }
        Object header1 = fields.get(1);
        Object header2 = fields.get(2);
        if (!(header1 instanceof Long) || (Long) header1 != 0x20120312L * 2
                || !(header2 instanceof Long) || (Long) header2 != 2L) {
            throw new IllegalArgumentException("invalid-sdk-response-header");
        }
        Object cipher = fields.get(6);
        if (!(cipher instanceof byte[])) {
            Object code = fields.get(3);
            if (code instanceof Long) {
                throw new IllegalArgumentException("sdk-exchange-refused:" + unzigzag((Long) code));
            }
            throw new IllegalArgumentException("missing-sdk-response-ciphertext");
        }
        byte[] decoded = decryptPayload((byte[]) cipher, common, inner, true);
        String token = null;
        Long statusValue = null;
        for (Field field : wireFields(decoded)) {
            if (field.number == 1 && field.encoding == 2) {
                token = new String((byte[]) field.value, java.nio.charset.StandardCharsets.UTF_8);
            } else if (field.number == 2 && field.encoding == 0) {
                statusValue = (Long) field.value;
            }
        }
        if (token == null || statusValue == null) throw new IllegalArgumentException("incomplete-sdk-session");
        long status = unzigzag(statusValue);
        if (status != 200 && status != 202) {
            throw new IllegalArgumentException("sdk-session-status:" + status);
        }
        return new String[]{token, String.valueOf(status)};
    }

    private static long unzigzag(long value) {
        return (value >>> 1) ^ -(value & 1);
    }
    // ------------------------------------------------------------------ 基元

    public static List<Field> wireFields(byte[] data) {
        if (data == null || data.length > 8192) throw new IllegalArgumentException("invalid-sdk-wire-data");
        List<Field> rows = new ArrayList<>();
        int cursor = 0;
        while (cursor < data.length) {
            long tag = readVarint(data, cursor);
            cursor = cursorHolder;
            int number = (int) (tag >>> 3);
            int encoding = (int) (tag & 7);
            if (number < 1) throw new IllegalArgumentException("invalid-sdk-wire-field");
            Object value;
            if (encoding == 0) {
                value = readVarint(data, cursor);
                cursor = cursorHolder;
            } else if (encoding == 1 || encoding == 2 || encoding == 5) {
                int size = encoding == 2 ? (int) readVarint(data, cursor) : (encoding == 1 ? 8 : 4);
                if (encoding == 2) cursor = cursorHolder;
                if (size < 0 || size > data.length - cursor) {
                    throw new IllegalArgumentException("truncated-sdk-wire-field");
                }
                value = slice(data, cursor, size);
                cursor += size;
            } else {
                throw new IllegalArgumentException("unsupported-sdk-wire-encoding");
            }
            rows.add(new Field(number, encoding, value));
            if (rows.size() > 512) throw new IllegalArgumentException("too-many-sdk-wire-fields");
        }
        return rows;
    }

    private static int cursorHolder;

    private static long readVarint(byte[] data, int offset) {
        long result = 0;
        int cursor = offset;
        for (int part = 0; part < 10; part++) {
            if (cursor >= data.length) throw new IllegalArgumentException("truncated-sdk-wire-number");
            int value = data[cursor++] & 0xFF;
            result |= ((long) (value & 127)) << (7 * part);
            if (value < 128) {
                cursorHolder = cursor;
                return result;
            }
        }
        throw new IllegalArgumentException("invalid-sdk-wire-number");
    }

    private static byte[] protobufVarint(int field, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 0);
        writeVarint(out, value);
        return out.toByteArray();
    }

    private static byte[] protobufBytes(int field, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 2);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        while (true) {
            if ((value & ~0x7FL) == 0) {
                out.write((int) value);
                return;
            }
            out.write((int) ((value & 0x7F) | 0x80));
            value >>>= 7;
        }
    }

    public static int crc16(byte[] data) {
        int crc = 0;
        for (byte b : data) {
            crc ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = ((crc & 0x8000) != 0) ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF;
            }
        }
        return crc & 0xFFFF;
    }

    private static byte[] deflate(byte[] plaintext) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(plaintext);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
            byte[] compressed = out.toByteArray();
            byte[] result = compressed.clone();
            if (result.length >= 2) {
                result[0] = 0x78;
                result[1] = 0x01;
            }
            return result;
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] data) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                }
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static byte[] aesCbc(boolean encrypt, byte[] key, byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(slice(key, 0, 16), "AES"),
                new IvParameterSpec(slice(key, 16, 16)));
        return cipher.doFinal(data);
    }

    private static byte[] plainPad(byte[] data) {
        int padding = 16 - data.length % 16;
        byte[] out = new byte[data.length + padding];
        System.arraycopy(data, 0, out, 0, data.length);
        for (int i = data.length; i < out.length; i++) out[i] = (byte) padding;
        return out;
    }

    private static byte[] unpad(byte[] data) {
        int padding = data[data.length - 1] & 0xFF;
        if (padding < 1 || padding > 16) throw new IllegalArgumentException("invalid-sdk-padding");
        for (int i = 0; i < padding; i++) {
            if ((data[data.length - 1 - i] & 0xFF) != padding) {
                throw new IllegalArgumentException("invalid-sdk-padding");
            }
        }
        return slice(data, 0, data.length - padding);
    }

    public static byte[] rc4(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        int j = 0;
        for (int i = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int temp = s[i]; s[i] = s[j]; s[j] = temp;
        }
        int i = 0;
        j = 0;
        byte[] out = new byte[data.length];
        for (int k = 0; k < data.length; k++) {
            i = (i + 1) & 0xFF;
            j = (j + s[i]) & 0xFF;
            int temp = s[i]; s[i] = s[j]; s[j] = temp;
            out[k] = (byte) (data[k] ^ s[(s[i] + s[j]) & 0xFF]);
        }
        return out;
    }

    public static byte[] base64Decode(byte[] value) {
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) table[i] = -1;
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < alphabet.length(); i++) table[alphabet.charAt(i)] = i;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (byte b : value) {
            int c = b & 0xFF;
            if (c == '=' ) break;
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue;
            int digit = table[c];
            if (digit < 0) throw new IllegalArgumentException("invalid-base64");
            buffer = (buffer << 6) | digit;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >>> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static byte[] md5(byte[] data) throws Exception {
        return MessageDigest.getInstance("MD5").digest(data);
    }

    private static byte[] sha1(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    public static byte[] slice(byte[] data, int offset, int length) {
        byte[] out = new byte[length];
        System.arraycopy(data, offset, out, 0, length);
        return out;
    }

    private static void reverse(byte[] data) {
        for (int i = 0, j = data.length - 1; i < j; i++, j--) {
            byte temp = data[i]; data[i] = data[j]; data[j] = temp;
        }
    }

    private static int readIntBE(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private static void writeIntBE(byte[] data, int offset, long value) {
        data[offset] = (byte) ((value >>> 24) & 0xFF);
        data[offset + 1] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 3] = (byte) (value & 0xFF);
    }

    private static void writeIntLE(ByteArrayOutputStream out, long value) {
        out.write((int) (value & 0xFF));
        out.write((int) ((value >>> 8) & 0xFF));
        out.write((int) ((value >>> 16) & 0xFF));
        out.write((int) ((value >>> 24) & 0xFF));
    }

    private static void writeIntLE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    public static final class Field {
        public final int number;
        public final int encoding;
        public final Object value;
        Field(int number, int encoding, Object value) {
            this.number = number;
            this.encoding = encoding;
            this.value = value;
        }
    }
}
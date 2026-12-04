package cn.hongguo.tv.v5;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * TT「tt-data」载荷加密（设备注册用）。
 *
 * 与桌面端 vendor/TTEncrypt.py 等价，但不需要那 1700 行混淆实现：
 *   gzip(level 9, mtime 0) 并把前 10 字节改成 1f8b08 + 6 个 0
 *   k1 = sha512(rand) + ORD_LIST（64 字节常量）
 *   k2 = sha512(k1)，key = k2[0:16]，iv = k2[16:32]
 *   body = PKCS7(sha512(gz) + gz)，AES-128-CBC 加密
 *   输出 = "tc 05 10 00 00" + rand + 密文
 * 已在单测里用桌面端向量逐字节对齐（TTEncryptTest）。
 */
final class TTEncrypt {

    private static final byte[] ORD_LIST = hex("4dd4c2e6b83162090e52b3c7a6733ba41cb2462b829ab58a196b39db57177524f49baf7f08e8d68d26a72e37c1a95a2f1f05a51892aef2949732b62a38aadd58");
    private static final byte[] MAGIC = {0x74, 0x63, 0x05, 0x10, 0x00, 0x00};

    private TTEncrypt() {}

    static byte[] encrypt(byte[] payload) throws Exception {
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        return encrypt(payload, random);
    }

    static byte[] encrypt(byte[] payload, byte[] random) throws Exception {
        if (random == null || random.length != 32) throw new IllegalArgumentException("invalid-tt-random");
        byte[] gzip = gzip(payload);
        byte[] keyStream = sha512(random);
        ByteArrayOutputStream chain = new ByteArrayOutputStream();
        chain.write(keyStream);
        chain.write(ordList());
        byte[] k2 = sha512(chain.toByteArray());
        byte[] key = Arrays.copyOfRange(k2, 0, 16);
        byte[] iv = Arrays.copyOfRange(k2, 16, 32);

        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        plain.write(sha512(gzip));
        plain.write(gzip);
        byte[] body = pkcs7(plain.toByteArray());

        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] encrypted = cipher.doFinal(body);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(MAGIC);
        out.write(random);
        out.write(encrypted);
        return out.toByteArray();
    }

    /** 解密上游返回的 TT 载荷（响应以 tc 05 10 开头时才需要）。 */
    static byte[] decrypt(byte[] data) throws Exception {
        if (data == null || data.length < 38 + 16 || !startsWithMagic(data)) {
            throw new IllegalArgumentException("not-tt-data");
        }
        byte[] random = Arrays.copyOfRange(data, 6, 38);
        ByteArrayOutputStream chain = new ByteArrayOutputStream();
        chain.write(sha512(random));
        chain.write(ordList());
        byte[] k2 = sha512(chain.toByteArray());
        byte[] key = Arrays.copyOfRange(k2, 0, 16);
        byte[] iv = Arrays.copyOfRange(data, 38, 54);
        byte[] ciphertext = Arrays.copyOfRange(data, 54, data.length);

        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] plain = cipher.doFinal(ciphertext);
        int pad = plain[plain.length - 1] & 0xFF;
        if (pad < 1 || pad > 16) throw new IllegalArgumentException("invalid-tt-padding");
        plain = Arrays.copyOfRange(plain, 0, plain.length - pad);
        if (plain.length < 48) throw new IllegalArgumentException("invalid-tt-plain");
        return gunzip(Arrays.copyOfRange(plain, 48, plain.length));
    }

    static boolean startsWithMagic(byte[] data) {
        if (data.length < 3) return false;
        return (data[0] & 0xFF) == 0x74 && (data[1] & 0xFF) == 0x63 && (data[2] & 0xFF) == 0x05;
    }

    // ------------------------------------------------------------- 内部

    private static byte[] gzip(byte[] payload) {
        Deflater deflater = new Deflater(9, true);
        byte[] compressed;
        try {
            deflater.setInput(payload);
            deflater.finish();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] block = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(block);
                buffer.write(block, 0, count);
            }
            compressed = buffer.toByteArray();
        } finally {
            deflater.end();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x1F);
        out.write(0x8B);
        out.write(0x08);
        for (int i = 0; i < 7; i++) out.write(0x00);
        out.write(compressed, 0, compressed.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(payload, 0, payload.length);
        long value = crc.getValue();
        for (int i = 0; i < 4; i++) out.write((int) ((value >>> (8 * i)) & 0xFF));
        for (int i = 0; i < 4; i++) out.write((payload.length >>> (8 * i)) & 0xFF);
        return out.toByteArray();
    }

    private static byte[] gunzip(byte[] data) throws Exception {
        try (GZIPInputStream input = new GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int count;
            while ((count = input.read(block)) > 0) out.write(block, 0, count);
            return out.toByteArray();
        }
    }

    private static byte[] pkcs7(byte[] data) {
        int padding = 16 - data.length % 16;
        byte[] out = Arrays.copyOf(data, data.length + padding);
        for (int i = data.length; i < out.length; i++) out[i] = (byte) padding;
        return out;
    }

    private static byte[] ordList() {
        return ORD_LIST;
    }

    private static byte[] sha512(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-512").digest(data);
    }

    private static byte[] hex(String value) {
        int length = value.length() / 2;
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}

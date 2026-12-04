package cn.hongguo.tv.v5;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 对照桌面端（Python）生成的向量，验证 v5 线格式移植是否逐字节一致。
 * 向量文件：app/src/testPhone/resources/v5-vectors.txt（只含哈希与合成密钥，无真实密钥）。
 */
public class V5CodecTest {

    private static Map<String, String> vectors() throws Exception {
        Map<String, String> out = new HashMap<>();
        try (InputStream stream = V5CodecTest.class.getClassLoader().getResourceAsStream("v5-vectors.txt")) {
            if (stream == null) throw new IllegalStateException("missing v5-vectors.txt");
            String text = new String(readAll(stream), StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                int equals = line.indexOf('=');
                if (equals > 0) out.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim());
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream stream) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = stream.read(buffer)) > 0) out.write(buffer, 0, count);
        return out.toByteArray();
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    public void xteaMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] plain = hex(v.get("xtea_plain"));
        byte[] key = hex(v.get("xtea_key"));
        byte[] nonce = hex(v.get("xtea_nonce"));
        byte[] encrypted = V5Codec.xteaChain(plain, key, nonce, false);
        assertArrayEquals(hex(v.get("xtea_enc")), encrypted);
        assertArrayEquals(plain, V5Codec.xteaChain(encrypted, key, nonce, true));
    }

    @Test
    public void payloadRoundTripMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] common = hex(v.get("codec_common"));
        byte[] inner = hex(v.get("codec_inner"));
        byte[] nonce = hex("11223344");
        byte[] payload = hex(v.get("codec_payload"));
        byte[] cipher = V5Codec.encryptPayload(payload, common, inner, nonce, 0x5A);
        assertArrayEquals(hex(v.get("codec_cipher")), cipher);
        assertArrayEquals(payload, V5Codec.decryptPayload(cipher, common, inner, false));
    }

    @Test
    public void exchangeRequestMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] request = V5Codec.exchangeRequest(hex("0801"), 1700000000000L,
                hex(v.get("codec_common")), hex(v.get("codec_inner")), hex("11223344"), 0x5A);
        assertArrayEquals(hex(v.get("codec_request")), request);
    }

    @Test
    public void crc16MatchesCrcHqx() {
        // binascii.crc_hqx(b"123456789", 0) == 0x31c3
        assertEquals(0x31C3, V5Codec.crc16("123456789".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    public void sdkImagePartsMatchDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] image = sdkImage();
        if (image == null) {
            return; // 单测环境没有随包 so 时跳过（真机/CI 有）
        }
        V5Codec.ImageParts parts = V5Codec.readSdkImage(image);
        assertEquals(v.get("frame_sha256"), sha256(parts.frame));
        assertEquals(v.get("inner_sha256"), sha256(parts.exchangeInnerKey));
        assertEquals(v.get("substitutions_sha1"), sha1(parts.substitutions));
    }

    private static byte[] sdkImage() throws Exception {
        java.io.File file = new java.io.File("src/main/jniLibs/arm64-v8a/libhongguo_signer.so");
        if (!file.isFile()) file = new java.io.File("app/src/main/jniLibs/arm64-v8a/libhongguo_signer.so");
        if (!file.isFile()) return null;
        return java.nio.file.Files.readAllBytes(file.toPath());
    }

    private static String sha256(byte[] data) throws Exception {
        return hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String sha1(byte[] data) throws Exception {
        return hex(java.security.MessageDigest.getInstance("SHA-1").digest(data));
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte b : data) text.append(String.format("%02x", b));
        return text.toString();
    }

    @Test
    public void configDecodeProducesBothKeys() throws Exception {
        Map<String, String> v = vectors();
        byte[] encoded = config();
        if (encoded == null) return;
        V5Codec.Materials materials = V5Codec.decodeAppConfig(encoded, "8662");
        assertEquals(32, materials.signingKey.length);
        assertEquals(32, materials.exchangeKey.length);
        assertEquals(v.get("sign_key_sha256"), sha256(materials.signingKey));
        assertEquals(v.get("common_key_sha256"), sha256(materials.exchangeKey));
        assertTrue(true);
    }

    private static byte[] config() throws Exception {
        java.io.File file = new java.io.File("src/main/assets/sdk-app-config.encoded");
        if (!file.isFile()) file = new java.io.File("app/src/main/assets/sdk-app-config.encoded");
        if (!file.isFile()) return null;
        return java.nio.file.Files.readAllBytes(file.toPath());
    }
}

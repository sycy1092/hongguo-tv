package cn.hongguo.tv.v5;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** medusa 信封与分组密码对照桌面端向量（合成输入，无真实密钥）。 */
public class V5CipherTest {

    private static Map<String, String> vectors() throws Exception {
        Map<String, String> out = new HashMap<>();
        try (InputStream stream = V5CipherTest.class.getClassLoader().getResourceAsStream("v5-envelope-vectors.txt")) {
            if (stream == null) throw new IllegalStateException("missing v5-envelope-vectors.txt");
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int count;
            while ((count = stream.read(block)) > 0) buffer.write(block, 0, count);
            for (String line : new String(buffer.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
                int equals = line.indexOf('=');
                if (equals > 0) out.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim());
            }
        }
        return out;
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte b : data) text.append(String.format("%02x", b));
        return text.toString();
    }

    private static byte[] substitutions() {
        byte[] out = new byte[1024];
        for (int i = 0; i < out.length; i++) out[i] = (byte) ((i * 37 + 11) % 256);
        return out;
    }

    @Test
    public void scrambleKeyMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[][] derived = V5Cipher.deriveScrambleKey(hex(v.get("seed")),
                (int) Long.parseLong(v.get("key_nonce")));
        assertEquals(v.get("scramble_key"), hex(derived[0]));
        assertEquals(v.get("scramble_mask"), hex(derived[1]));
    }

    @Test
    public void scrambleMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        assertEquals(v.get("scramble"),
                hex(V5Cipher.scramble(hex(v.get("proto")), hex(v.get("scramble_key")))));
    }

    @Test
    public void compactCipherMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        assertEquals(v.get("compact"), hex(V5Cipher.compactCipherV5(
                hex(v.get("cipher_payload")),
                Integer.parseInt(v.get("seconds")), hex(v.get("seed")), substitutions())));
    }

    @Test
    public void envelopeMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        String envelope = V5Cipher.envelopeV5(
                hex(v.get("proto")), hex(v.get("query_digest")), hex(v.get("body_proof")),
                Integer.parseInt(v.get("seconds")), Integer.parseInt(v.get("key_nonce")),
                Integer.parseInt(v.get("frame_nonce")), hex(v.get("seed")), hex(v.get("frame")),
                hex(v.get("prefix")), substitutions());
        assertEquals(v.get("envelope"), envelope);
    }
}

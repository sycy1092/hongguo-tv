package cn.hongguo.tv.v5;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** TT 载荷加密与桌面端 TTEncrypt.py 的向量对齐。 */
public class TTEncryptTest {

    private static Map<String, String> vectors() throws Exception {
        Map<String, String> out = new HashMap<>();
        try (InputStream stream = TTEncryptTest.class.getClassLoader().getResourceAsStream("tt-vectors.txt")) {
            if (stream == null) throw new IllegalStateException("missing tt-vectors.txt");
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

    @Test
    public void encryptMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] body = TTEncrypt.encrypt(v.get("payload").getBytes(StandardCharsets.UTF_8),
                hex(v.get("rand")));
        org.junit.Assert.assertEquals(v.get("body"), hex(body));
    }

    @Test
    public void decryptRoundTrips() throws Exception {
        Map<String, String> v = vectors();
        byte[] plain = TTEncrypt.decrypt(hex(v.get("body")));
        assertTrue(new String(plain, StandardCharsets.UTF_8).contains("ss_app_log"));
    }
}

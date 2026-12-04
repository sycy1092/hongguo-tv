package cn.hongguo.tv.v5;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** SM3 / selector / checksum / gorgon / digest 帧与桌面端的向量对齐。 */
public class V5SignTest {

    private static Map<String, String> vectors() throws Exception {
        Map<String, String> out = new HashMap<>();
        try (InputStream stream = V5SignTest.class.getClassLoader().getResourceAsStream("v5-sign-vectors.txt")) {
            if (stream == null) throw new IllegalStateException("missing v5-sign-vectors.txt");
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
    public void sm3MatchesReference() {
        assertEquals("66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0",
                hex(V5Sign.sm3("abc".getBytes(StandardCharsets.US_ASCII))));
    }

    @Test
    public void selectorAndChecksumMatchDesktop() throws Exception {
        Map<String, String> v = vectors();
        byte[] query = hex(v.get("query"));
        byte[] body = hex(v.get("body"));
        long seconds = Long.parseLong(v.get("seconds"));
        byte[] queryDigest = V5Sign.sm3(query);
        byte[] bodyDigest = java.security.MessageDigest.getInstance("MD5").digest(body);
        assertEquals(v.get("selector"),
                String.format("%08x", V5Sign.selector(queryDigest, bodyDigest, seconds)));
        assertEquals(v.get("checksum"),
                String.format("%08x", V5Sign.checksum(hex("000102030405060708090a0b0c0d0e0f"))));
        assertEquals(v.get("sm3_query"), hex(queryDigest));
    }

    @Test
    public void arc4IntermediateMatchesReference() {
        assertEquals("f92169688c4195a64f2f404df457857e3fc804a3",
                hex(V5Codec.rc4(hex("4a0a1612476c0434"),
                        hex("c3884cd330dd5e4c0000000000030a046553f100"))));
    }

    @Test
    public void gorgonMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        String gorgon = V5Sign.gorgonV5(hex(v.get("query")), hex(v.get("body")),
                Long.parseLong(v.get("seconds")), Integer.parseInt(v.get("gorgon_nonce")),
                new byte[]{0x0A, 0x04});
        assertEquals(v.get("gorgon"), gorgon);
    }

    @Test
    public void digestFrameMatchesDesktop() throws Exception {
        Map<String, String> v = vectors();
        // 桌面端用固定 core（返回 00..0f）生成向量，这里用同样的桩。
        V5Sign.Core stub = (payload, mode, seconds) -> hex("000102030405060708090a0b0c0d0e0f");
        byte[] digest = V5Sign.digestV5(hex(v.get("query")), hex(v.get("body")),
                Long.parseLong(v.get("seconds")), stub);
        assertEquals(v.get("digest_v5"), hex(digest));
    }
}
package cn.hongguo.tv.account;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** 登录码编解码：电脑端导出、手机端解析用的是同一套字段。 */
public class LoginCodeTest {

    @Test public void roundTripsChineseNameAndCookie() {
        String code = cn.hongguo.tv.account.LoginCode.encode("cookie=1; sid=abc", "token-value", "1234567890", "用户名86799774");
        cn.hongguo.tv.account.LoginCode.Session session = cn.hongguo.tv.account.LoginCode.parse(code);
        assertEquals("cookie=1; sid=abc", session.cookie);
        assertEquals("token-value", session.token);
        assertEquals("1234567890", session.uid);
        assertEquals("用户名86799774", session.name);
        assertTrue(session.usable());
    }

    @Test public void acceptsPastedTextWithWhitespaceAndPadding() {
        String code = cn.hongguo.tv.account.LoginCode.encode("c", "t", "u", "n");
        String pasted = "  " + code + "\n";
        cn.hongguo.tv.account.LoginCode.Session session = cn.hongguo.tv.account.LoginCode.parse(pasted);
        assertEquals("c", session.cookie);
        assertEquals("t", session.token);
    }

    @Test public void emptyCredentialsAreNotUsable() {
        assertFalse(new cn.hongguo.tv.account.LoginCode.Session("", "", "u", "n").usable());
        assertTrue(new cn.hongguo.tv.account.LoginCode.Session("", "token-only", "u", "n").usable());
    }

    @Test public void rejectsGarbageInsteadOfImportingSomethingWrong() {
        for (String bad : new String[]{"", "   ", "!!!!", "not-base64-json"}) {
            try {
                cn.hongguo.tv.account.LoginCode.parse(bad);
                fail("should reject: " + bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test public void decodesASyntheticDesktopPayload() throws Exception {
        String json = "{\"v\":1,\"cookie\":\"sid=1\",\"token\":\"\",\"uid\":\"42\",\"name\":\"测试\"}";
        String urlSafe = cn.hongguo.tv.account.LoginCode.encode(json.getBytes("UTF-8"));
        cn.hongguo.tv.account.LoginCode.Session session = cn.hongguo.tv.account.LoginCode.parse(urlSafe);
        assertEquals("sid=1", session.cookie);
        assertEquals("", session.token);
        assertEquals("42", session.uid);
        assertEquals("测试", session.name);
    }

    @Test public void decodesGzippedDesktopPayload() throws Exception {
        String json = "{\"v\":1,\"cookie\":\"sid=gzip\",\"token\":\"tok\",\"uid\":\"7\",\"name\":\"名字\"}";
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(buffer);
        gzip.write(json.getBytes("UTF-8"));
        gzip.close();
        cn.hongguo.tv.account.LoginCode.Session session = cn.hongguo.tv.account.LoginCode.parse(cn.hongguo.tv.account.LoginCode.encode(buffer.toByteArray()));
        assertEquals("sid=gzip", session.cookie);
        assertEquals("tok", session.token);
        assertEquals("7", session.uid);
        assertEquals("名字", session.name);
    }
}

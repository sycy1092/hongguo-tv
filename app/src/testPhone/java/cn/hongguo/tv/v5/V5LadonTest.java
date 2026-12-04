package cn.hongguo.tv.v5;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** X-Ladon 与 ladon 状态推进的向量校验。 */
public class V5LadonTest {

    @Test
    public void ladonMatchesDesktop() {
        assertEquals("ESIzRHuyL06LQkTYYqSn6HSgS6BuSZJoZukVPNtFxAmXgzie",
                V5Ladon.ladonEncrypt(1700000000L, 646637794L, 8662L,
                        new byte[]{0x11, 0x22, 0x33, 0x44}));
    }

    @Test
    public void advanceLadonMatchesDesktop() {
        assertEquals(2736299827L, V5Ladon.advanceLadon(0x12345678, 0x1122334455667780L, 1700000000) & 0xFFFFFFFFL);
        assertEquals(2993987914L, V5Ladon.advanceLadon(0, 0L, 0) & 0xFFFFFFFFL);
        assertEquals(2993987930L, V5Ladon.advanceLadon(0xFFFFFFFF, -1L, 1) & 0xFFFFFFFFL);
    }
}
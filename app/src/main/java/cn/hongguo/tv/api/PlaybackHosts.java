package cn.hongguo.tv.api;

/**
 * 取流 host 健康表（对齐上游 PlaybackRouteHealth 的思路）：
 * 某个 host 取流连续回空包/失败后按指数冷却（60s 起，最长 30 分钟），后续优先试别的 host；
 * 一次成功就清零该 host 的失败记录。之前我们只有一个写死的 host，被限流后会一直原地重试。
 */
final class PlaybackHosts {
    /** 上游 PlaybackRouteConfig.BUILTIN_HOSTS 的同一组 host。 */
    static final String[] HOSTS = {
            "https://api5-normal-sinfonlinea.fqnovel.com",
            "https://api5-normal-sinfonlineb.fqnovel.com",
            "https://api5-normal-sinfonlinec.fqnovel.com",
            "https://api5-normal.fqnovel.com",
    };
    private static final long BASE_COOLDOWN_MS = 60_000L;
    private static final long MAX_COOLDOWN_MS = 30 * 60_000L;
    private static final int MAX_FAILURES = 6;

    private static final int[] FAILURES = new int[HOSTS.length];
    private static final long[] UNTIL = new long[HOSTS.length];

    private PlaybackHosts() {
    }

    /** 按「没冷却的优先、失败次数少的优先」排好 host 顺序。 */
    static synchronized String[] order() {
        long now = System.currentTimeMillis();
        Integer[] idx = new Integer[HOSTS.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> {
            boolean ca = UNTIL[a] > now, cb = UNTIL[b] > now;
            if (ca != cb) return ca ? 1 : -1;
            if (FAILURES[a] != FAILURES[b]) return Integer.compare(FAILURES[a], FAILURES[b]);
            return Integer.compare(a, b);
        });
        String[] out = new String[HOSTS.length];
        for (int i = 0; i < out.length; i++) out[i] = HOSTS[idx[i]];
        return out;
    }

    static synchronized void success(String host) {
        int i = index(host);
        if (i >= 0) {
            FAILURES[i] = 0;
            UNTIL[i] = 0;
        }
    }

    static synchronized void failure(String host) {
        int i = index(host);
        if (i < 0) return;
        FAILURES[i] = Math.min(MAX_FAILURES, FAILURES[i] + 1);
        long delay = BASE_COOLDOWN_MS << Math.min(5, FAILURES[i] - 1);
        UNTIL[i] = System.currentTimeMillis() + Math.min(MAX_COOLDOWN_MS, delay);
    }

    private static int index(String host) {
        for (int i = 0; i < HOSTS.length; i++) if (HOSTS[i].equals(host)) return i;
        return -1;
    }
}

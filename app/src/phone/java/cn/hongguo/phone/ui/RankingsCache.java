package cn.hongguo.phone.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;

import cn.hongguo.tv.api.Api;

/**
 * 排行榜内存缓存（进程内，15 分钟有效）。
 *
 * 推荐页加载完后会后台预热默认榜（系列剧·推荐），排行榜页打开时直接命中；
 * 同一榜单正在预热时排行榜页会等同一个请求的结果，不会重复发一份。
 */
final class RankingsCache {

    private static final long TTL_MS = 15 * 60_000L;
    /** 和排行榜页一致，取前 50 部。 */
    private static final int LIMIT = 50;

    private static final Object LOCK = new Object();
    private static final Map<String, Entry> ENTRIES = new HashMap<>();
    private static final Map<String, FutureTask<List<Api.Series>>> INFLIGHT = new HashMap<>();
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "phone-rank-prefetch");
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    private RankingsCache() {
    }

    private static String key(String category, String board) {
        return category + "|" + board;
    }

    /** 命中且未过期时返回副本，否则返回 null。 */
    static List<Api.Series> peek(String category, String board) {
        synchronized (LOCK) {
            Entry entry = ENTRIES.get(key(category, board));
            if (entry == null || System.currentTimeMillis() - entry.at > TTL_MS) return null;
            return new ArrayList<>(entry.rows);
        }
    }

    /** 后台预热一个榜单；已缓存或正在取就不重复请求。 */
    static void prefetch(final Api api, final String category, final String board) {
        final String key = key(category, board);
        synchronized (LOCK) {
            Entry entry = ENTRIES.get(key);
            if (entry != null && System.currentTimeMillis() - entry.at <= TTL_MS) return;
            if (INFLIGHT.containsKey(key)) return;
            startLocked(api, category, board, key);
        }
    }

    /**
     * 排行榜页用：命中缓存立即返回；否则加入并等待同一个请求。
     * 在后台线程调用（排行榜页的 loader 线程）。
     */
    static List<Api.Series> fetch(Api api, String category, String board) throws Exception {
        final String key = key(category, board);
        FutureTask<List<Api.Series>> task;
        synchronized (LOCK) {
            Entry entry = ENTRIES.get(key);
            if (entry != null && System.currentTimeMillis() - entry.at <= TTL_MS) {
                return new ArrayList<>(entry.rows);
            }
            task = INFLIGHT.get(key);
            if (task == null) task = startLocked(api, category, board, key);
        }
        try {
            return new ArrayList<>(task.get());
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new Exception(cause == null ? error.getMessage() : cause.getMessage());
        }
    }

    /** 调用者必须持有 LOCK。 */
    private static FutureTask<List<Api.Series>> startLocked(final Api api, final String category,
                                                           final String board, final String key) {
        FutureTask<List<Api.Series>> task = new FutureTask<>(() -> {
            try {
                List<Api.Series> rows = api.rank(category, board, LIMIT);
                synchronized (LOCK) {
                    ENTRIES.put(key, new Entry(new ArrayList<>(rows), System.currentTimeMillis()));
                    INFLIGHT.remove(key);
                }
                return rows;
            } catch (Exception error) {
                synchronized (LOCK) {
                    INFLIGHT.remove(key);
                }
                throw error;
            } catch (Error error) {
                synchronized (LOCK) {
                    INFLIGHT.remove(key);
                }
                throw error;
            }
        });
        INFLIGHT.put(key, task);
        POOL.execute(task);
        return task;
    }

    private static final class Entry {
        final List<Api.Series> rows;
        final long at;

        Entry(List<Api.Series> rows, long at) {
            this.rows = rows;
            this.at = at;
        }
    }
}

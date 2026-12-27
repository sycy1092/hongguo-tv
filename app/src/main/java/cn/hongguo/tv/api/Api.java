package cn.hongguo.tv.api;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import cn.hongguo.tv.net.Http;
import cn.hongguo.tv.net.Http;
import cn.hongguo.tv.sign.RequestSigner;

/**
 * 内容接口客户端。
 *
 * 关键事实（2026-10-20 实测确认）：
 *   1. video_model / search 这两个接口**必须签名**，免签返回空 body。
 *   2. video_model 不带 need_all_video_definition=1 时只返回 1 档
 *      （恒为 720p bytevc2，本地解不了 bv2C 盒 → 整集播不了）。
 *      带上才返回全部档位，其中 1080p 是 bytevc1(H.265)，可正常解码。
 *   3. 搜索接口要求 iid（且不能同时带 device_id），否则 100103 PARAM_INVALID。
 */
public final class Api {

    private static final String TAG = "HgApi";
    private static final String HOST = "https://api5-normal-sinfonlinea.fqnovel.com";
    /** 取流 host 轮换时覆盖 url() 用哪个 host（null = 默认 HOST）。 */
    private static final ThreadLocal<String> HOST_OVERRIDE = new ThreadLocal<>();
    private static final String PREFS = "hg_device";
    private static final String K_IID = "iid";
    private static final String K_CDID = "cdid";

    /** 取流时发现当前注册身份取不到流（登录态是按随包身份建的）后，后续请求都改用随包身份。 */
    private static final String K_USE_BUNDLED = "identity_use_bundled";
    private static final ThreadLocal<Boolean> BUNDLED_REQUEST = new ThreadLocal<>();

    /** 兜底身份：随包的已注册设备（来自桌面端 device-bundled.json）。 */
    private static final String DEV_IID = "1483706410472489";
    private static final String DEV_CDID = "e6225c85-a5d9-420c-8a4f-44ae89f87f3e";
    private static final String DEV_DEVICE_ID = "1483706410468393";

    /** 设备身份配置文件（assets 内 JSON，可随 APK 更新替换而不改代码）。 */
    private static final String ASSET_DEVICE = "device.json";

    /** 与 PC 端一致的 UA：服务端会校验 UA 里的机型与 device_type 自洽。 */
    private static final String UA =
            "com.phoenix.read/74732 (Linux; U; Android 15; zh_CN_#Hans; V2364A; "
                    + "Build/V417IR;tt-ok/3.12.13.20)";

    private final RequestSigner signer;
    private final Http.Signer signerAdapter;
    private final String iid;
    private final String cdid;

    private final Context context;

    public Api(Context context) {
        this.context = context.getApplicationContext();
        this.signer = new RequestSigner(context);
        this.signerAdapter = this::signInto;
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String iid = sp.getString(K_IID, null);
        String cdid = sp.getString(K_CDID, null);
        // 每次安装自己注册的身份优先：取流/搜索都按它校验，用随包的旧身份会被上游回空。
        // 例外：取流时发现注册身份取不到、随包身份能取到时（账号登录态是按随包身份建的），
        // 以后就固定用随包身份，别让新注册的设备 id 再把登录态冲掉。
        cn.hongguo.tv.v5.DeviceRegistration.Identity registered =
                cn.hongguo.tv.v5.DeviceRegistration.load(context);
        if (bundledIdentity()) {
            iid = DEV_IID;
            cdid = DEV_CDID;
            sp.edit().putString(K_IID, iid).putString(K_CDID, cdid).apply();
        } else if (registered != null && registered.iid != null && !registered.iid.isEmpty()
                && registered.cdid != null && !registered.cdid.isEmpty()) {
            iid = registered.iid;
            cdid = registered.cdid;
            sp.edit().putString(K_IID, iid).putString(K_CDID, cdid).apply();
        }
        if (iid == null || cdid == null) {
            // 设备身份必须用「已在服务端注册过」的那一组。
            //
            // 实测（MuMu / 2026-11-03）：随机 16 位 iid 会让 search 恒返回
            // 100103 PARAM_INVALID，同时 video_model 即使带
            // need_all_video_definition=1 也只回单档 360p（video_list 为空）。
            // 换成已注册身份后 search code=0（7 个 tab）、取流回 5 档。
            //
            // 身份从 assets/device.json 读，缺失才用内置常量兜底。
            String[] dev = readBundledDevice(context);
            iid = dev != null ? dev[0] : DEV_IID;
            cdid = dev != null ? dev[1] : DEV_CDID;
            sp.edit().putString(K_IID, iid).putString(K_CDID, cdid).apply();
        }
        this.iid = iid;
        this.cdid = cdid;

    }

    /** 读 assets/device.json，返回 {iid, cdid}；读不到或字段缺失返回 null。 */
    private static String[] readBundledDevice(Context ctx) {
        try (java.io.InputStream in = ctx.getAssets().open(ASSET_DEVICE)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 16384) {
                    return null;
                }
            }
            org.json.JSONObject j = new org.json.JSONObject(
                    new String(out.toByteArray(), "UTF-8"));
            String iid = j.optString("iid", "");
            String cdid = j.optString("cdid", "");
            if (iid.isEmpty() || cdid.isEmpty()) {
                return null;
            }
            return new String[]{iid, cdid};
        } catch (Exception e) {
            Log.w(TAG, "读取随包设备身份失败，用内置兜底", e);
            return null;
        }
    }

    private void signInto(String url, Map<String, String> headers, byte[] body) throws IOException {
        headers.putAll(signer.sign(url, headers, body));
    }

    private static String digits(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append((char) ('0' + (int) (Math.random() * 10)));
        }
        return sb.toString();
    }

    /** 基础 query 参数。iid 必带（搜索/取流都依赖它），device_id 刻意不带。 */
    private Map<String, String> baseQuery() {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("aid", "8662");
        q.put("app_name", "novelread");
        q.put("version_code", "74732");
        q.put("version_name", "7.4.7.32");
        q.put("channel", "vivo_8662_64");
        q.put("device_platform", "android");
        q.put("device_type", "V2364A");
        q.put("os_version", "15");
        q.put("update_version_code", "74732");
        q.put("iid", currentIid());
        q.put("cdid", currentCdid());
        q.put("device_id", currentDeviceId());
        return q;
    }

    private Map<String, String> headers(boolean json) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("user-agent", UA);
        h.put("accept", "application/json");
        // The desktop client always sends these two; without them the player
        // model routes answer HTTP 200 with a zero-byte body on this account.
        h.put("x-tt-store-region", "cn-sc");
        h.put("x-tt-store-region-src", "uid");
        h.put("passport-sdk-version", "5051452");
        cn.hongguo.tv.account.Account account = cn.hongguo.tv.account.Account.load(context);
        if (!account.cookie.isEmpty()) h.put("cookie", account.cookie);
        if (!account.token.isEmpty()) h.put("x-tt-token", account.token);
        if (json) {
            h.put("content-type", "application/json; charset=utf-8");
        }
        return h;
    }

    /** 官方 7.4.7.32 的播放模型请求路径（TV/手机共用）。 */
    private static boolean isPlaybackModelPath(String path) {
        return path.equals("/novel/player/multi_video_model/player/v1")
                || path.equals("/novel/player/video_model/v1/")
                || path.startsWith("/novel/player/multi_video_model/");
    }

    /** 播放模型的 cookie：把 install_id 换成当前安装的 iid（官方 App 的行为）。 */
    private static String playbackCookie(String accountCookie, String installId) {
        StringBuilder out = new StringBuilder();
        if (accountCookie != null && !accountCookie.isEmpty()) {
            for (String part : accountCookie.split(";")) {
                String one = part.trim();
                if (one.isEmpty()) continue;
                int equals = one.indexOf('=');
                String name = equals < 0 ? one : one.substring(0, equals).trim();
                if ("install_id".equalsIgnoreCase(name)) continue;
                if (out.length() > 0) out.append("; ");
                out.append(one);
            }
        }
        if (installId != null && !installId.isEmpty()) {
            if (out.length() > 0) out.append("; ");
            out.append("install_id=").append(installId);
        }
        return out.toString();
    }

    /** 官方 7.4.7.32 的取流请求头（上游 3c45b67 / 桌面版 a81e982 同款）。 */
    private Map<String, String> playbackHeaders() {
        long now = System.currentTimeMillis();
        Map<String, String> h = headers(true);
        String cookie = playbackCookie(h.get("cookie"), currentIid());
        if (!cookie.isEmpty()) h.put("cookie", cookie); else h.remove("cookie");
        h.put("user-agent", UA);
        h.put("accept-encoding", "gzip");
        h.put("accept", "application/json; charset=utf-8,application/x-protobuf");
        h.put("content-type", "application/json; charset=utf-8");
        h.put("x-xs-from-web", "0");
        h.put("x-ss-req-ticket", String.valueOf(now));
        int random = java.util.concurrent.ThreadLocalRandom.current().nextInt(100000000, 1000000000);
        h.put("x-reading-request", now + "-" + random);
        h.put("x-vc-bdturing-sdk-version", "4.0.3.cn");
        h.put("lc", "101");
        h.put("sdk-version", "2");
        h.put("passport-sdk-version", "5051452");
        h.put("x-tt-store-region", "cn-sc");
        h.put("x-tt-store-region-src", "uid");
        return h;
    }

    /** 需要 manifest_version_code 的播放器数据接口（缺该参数上游回 200+0 字节）。
     * 桌面端 A/B 只证实 /novel/player/ 需要；video_tab 注入反而会拿到空体。 */
    static boolean needsManifestVersion(String path) {
        return path.startsWith("/novel/player/");
    }

    /** 可测的完整 query 组装：含播放器数据路径的 manifest_version_code 注入。 */
    static String playerQuery(Map<String, String> base, String path, Map<String, String> extra) {
        Map<String, String> q = new LinkedHashMap<>(base);
        if (extra != null) q.putAll(extra);
        if (needsManifestVersion(path) && q.get("manifest_version_code") == null) {
            String version = q.get("version_code");
            q.put("manifest_version_code", version == null ? "74732" : version);
        }
        // 不用 Map.getOrDefault / stream / String.join：这三个都是 API 24+，
        // 而 Android 5.1 的盒子（API 22）上会 NoSuchMethodError。
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (query.length() > 0) query.append('&');
            query.append(e.getKey()).append('=').append(String.valueOf(e.getValue()));
        }
        return query.toString();
    }

    private String url(String path, Map<String, String> extra) {
        Map<String, String> q = baseQuery();
        if (extra != null) {
            q.putAll(extra);
        }
        if (needsManifestVersion(path) && q.get("manifest_version_code") == null) {
            // 取流接口缺非空 manifest_version_code 时上游回 HTTP 200 + 0 字节
            // （与桌面端 1.5.8 同一上游契约变更，A/B 已证实该值不被比对，
            // 只要求非空）。覆盖 /novel/player/ 与 /reading/bookapi/video_tab/
            // 两条真实取流路由，其他接口保持原契约。
            String version = q.get("version_code");
            q.put("manifest_version_code", version == null ? "74732" : version);
        }
        q.put("_rticket", String.valueOf(System.currentTimeMillis()));
        String baseHost = HOST_OVERRIDE.get();
        StringBuilder sb = new StringBuilder(baseHost == null ? HOST : baseHost).append(path).append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            first = false;
        }
        return sb.toString();
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** 把每次请求的结果追加到外部 files/net.log，排查「200 空包」时不用连 logcat。 */
    /** 临时诊断：把剧集列表里的第一个 vid 写到外部文件，方便在电脑上用 v5 探针复现。 */
    private void recordFirstVid(String seriesId, JSONObject raw) {
        try {
            JSONObject data = raw == null ? null : raw.optJSONObject("data");
            JSONObject entry = data == null ? null : data.optJSONObject(seriesId);
            JSONObject video = entry == null ? null : entry.optJSONObject("video_data");
            org.json.JSONArray list = video == null ? null : video.optJSONArray("video_list");
            if (list == null || list.length() == 0) return;
            org.json.JSONObject first = list.optJSONObject(0);
            String vid = first == null ? "" : first.optString("vid", "");
            if (vid.isEmpty()) return;
            java.io.File dir = context.getExternalFilesDir(null);
            if (dir == null) dir = context.getFilesDir();
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "vid.txt"), false);
            w.write(seriesId + " " + vid + "\\n");
            w.close();
        } catch (Exception ignored) { }
    }

    private void trace(String method, String path, int code, int bytes) {
        try {
            java.io.File dir = context.getExternalFilesDir(null);
            if (dir == null) dir = context.getFilesDir();
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "net.log"), true);
            w.write(System.currentTimeMillis() + " " + method + " " + path + " -> " + code
                    + " bytes=" + bytes + "\\n");
            w.close();
        } catch (Exception ignored) { }
    }

    private JSONObject get(String path, Map<String, String> extra) throws IOException {
        Http.Response r = Http.get(url(path, extra), headers(false), signerAdapter);
        trace("GET", path, r.code, r.body == null ? 0 : r.body.length());
        if (r.code == 200 && (r.body == null || r.body.isEmpty())) {
            // 200 + 空包：上游用这个方式表达"这次请求不算数"（风控/会话与设备不匹配）。
            throw new IOException("上游返回空响应（HTTP 200）：多半是登录态和本机设备对不上，"
                    + "去「我的」重新扫码登录一次再试");
        }
        if (!r.ok()) {
            throw new IOException("接口无响应（HTTP " + r.code + "）");
        }
        // 只记录结构诊断，原始响应可能包含带签名的取流地址。
        Log.d(TAG, path + " HTTP=" + r.code + " bytes=" + (r.body == null ? 0 : r.body.length()));
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            throw new IOException("响应格式异常");
        }
    }

    /** 临时探针：用本机 SDK 签名直接请求指定主机的取流路由（v5 实验用）。 */
    public JSONObject v5Post(String host, String path, JSONObject body) throws IOException {
        String url = "https://" + host + path;
        Map<String, String> h = headers(true);
        byte[] bytes = body.toString().getBytes("UTF-8");
        if (path.startsWith("/novel/player/")) {
            cn.hongguo.tv.account.ContentBody content = new cn.hongguo.tv.account.ContentBody(body);
            bytes = content.bytes;
            h.put("content-encoding", "gzip");
            h.put("x-ss-stub", content.digest);
        }
        h.putAll(signer.sign(url, h, bytes));
        Http.Response r = Http.post(url, h, bytes, signerAdapter);
        trace("POST5", path, r.code, r.body == null ? 0 : r.body.length());
        if (r.body == null || r.body.isEmpty()) {
            throw new IOException("v5 empty " + r.code);
        }
        try {
            return new JSONObject(r.body);
        } catch (Exception error) {
            throw new IOException("v5 nonJSON");
        }
    }

    private JSONObject post(String path, String jsonBody) throws IOException {
        Map<String,String> requestHeaders = isPlaybackModelPath(path) ? playbackHeaders() : headers(true);
        byte[] bytes = jsonBody.getBytes("UTF-8");
        if (path.startsWith("/novel/player/")) {
            try {
                cn.hongguo.tv.account.ContentBody body = new cn.hongguo.tv.account.ContentBody(new JSONObject(jsonBody));
                bytes = body.bytes;
                requestHeaders.put("content-encoding", "gzip");
                requestHeaders.put("x-ss-stub", body.digest);
            } catch (org.json.JSONException error) { throw new IOException("请求格式异常"); }
        }
        Http.Response r = Http.post(url(path, null), requestHeaders, bytes, signerAdapter);
        trace("POST", path, r.code, r.body == null ? 0 : r.body.length());
        if (r.code == 200 && (r.body == null || r.body.isEmpty())) {
            throw new IOException("上游返回空响应（HTTP 200）：多半是登录态和本机设备对不上，"
                    + "去「我的」重新扫码登录一次再试");
        }
        if (!r.ok()) {
            throw new IOException("接口无响应（HTTP " + r.code + "）");
        }
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            throw new IOException("响应格式异常");
        }
    }

    /** 首页推荐流（列表类接口，理论上可免签，这里仍走签名保持一致性）。 */
    public JSONObject feed() throws IOException {
        return get("/reading/bookapi/bookmall/tab/v", null);
    }

    /**
     * 首页推荐流（分页）。
     *
     * 实测（桌面端逐字段确认）：一页固定 6 条，stream_count 调多大都一样；
     * 游标是 tab_item[0].next_offset，不是 cell_data[0].next_offset（后者恒为 6）。
     * 不带 session_id 直接给 offset>0 会报 101116 SERVICE_ERROR，
     * 所以必须把上次返回的 session 带回来。
     *
     * @param session 上次返回的 session，首次传 ""
     * @param offset  上次返回的 offset，首次传 0
     */
    /** 每次请求现读：首次启动注册完设备后，不需要重建 Api 也能用上新身份。 */
    /** 每次请求现读：注册可能晚于 Api 构造，快照会让请求一直带旧身份。 */
    private boolean bundledIdentity() {
        if (Boolean.TRUE.equals(BUNDLED_REQUEST.get())) return true;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(K_USE_BUNDLED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String currentIid() {
        if (bundledIdentity()) return DEV_IID;
        cn.hongguo.tv.v5.DeviceRegistration.Identity registered =
                cn.hongguo.tv.v5.DeviceRegistration.load(context);
        if (registered != null && registered.iid != null && !registered.iid.isEmpty()) return registered.iid;
        String cached = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_IID, null);
        return cached == null ? DEV_IID : cached;
    }

    private String currentCdid() {
        if (bundledIdentity()) return DEV_CDID;
        cn.hongguo.tv.v5.DeviceRegistration.Identity registered =
                cn.hongguo.tv.v5.DeviceRegistration.load(context);
        if (registered != null && registered.cdid != null && !registered.cdid.isEmpty()) return registered.cdid;
        String cached = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_CDID, null);
        return cached == null ? DEV_CDID : cached;
    }

    private String currentDeviceId() {
        if (bundledIdentity()) return DEV_DEVICE_ID;
        // 和 iid 用同一套身份：本机注册的优先，别再混用随包旧 id。
        cn.hongguo.tv.v5.DeviceRegistration.Identity registered =
                cn.hongguo.tv.v5.DeviceRegistration.load(context);
        if (registered != null && registered.deviceId != null && !registered.deviceId.isEmpty()) {
            return registered.deviceId;
        }
        return cn.hongguo.tv.account.DeviceIdentity.load(context)[0];
    }

    public FeedPage feed(String session, int offset) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("tab_type", "26");
        q.put("tab_index", "0");
        q.put("offset", String.valueOf(Math.max(0, offset)));
        q.put("stream_count", "20");
        q.put("client_req_type", "2");
        q.put("client_template", "2");
        q.put("screen_width_px", "1350");
        if (session != null && !session.isEmpty()) {
            q.put("session_id", session);
        }
        JSONObject j = get("/reading/bookapi/bookmall/tab/v", q);

        FeedPage p = new FeedPage();
        p.session = session == null ? "" : session;
        p.offset = offset;
        JSONObject data = j.optJSONObject("data");
        JSONArray tabs = data == null ? null : data.optJSONArray("tab_item");
        JSONObject tab = tabs != null && tabs.length() > 0 ? tabs.optJSONObject(0) : null;
        if (tab == null) {
            return p;
        }
        // 游标在 tab 上，不在 cell 上
        p.session = tab.optString("session_id", p.session);
        p.offset = tab.optInt("next_offset", offset + 1);
        p.hasMore = tab.optBoolean("has_more", false);

        // 条目在 tab.cell_data[0].cell_data[*].video_data[*]
        JSONArray cells = tab.optJSONArray("cell_data");
        JSONObject first = cells != null && cells.length() > 0 ? cells.optJSONObject(0) : null;
        JSONArray inner = first == null ? null : first.optJSONArray("cell_data");
        if (inner != null) {
            for (int i = 0; i < inner.length(); i++) {
                JSONObject c = inner.optJSONObject(i);
                JSONArray vids = c == null ? null : c.optJSONArray("video_data");
                if (vids == null) {
                    continue;
                }
                for (int k = 0; k < vids.length(); k++) {
                    Series s = Series.from(vids.optJSONObject(k));
                    if (s != null) {
                        p.items.add(s);
                    }
                }
            }
        }
        return p;
    }

    /** Original comic boards remain available to older callers. */
    public List<Series> rank(String board, int limit) throws IOException {
        return rank("comic", board, limit);
    }

    /** Official series-album or comic ranking; never substitutes a browse sort. */
    public List<Series> rank(String category, String board, int limit) throws IOException {
        // The desktop client builds these two boards from the category browse
        // endpoint; the ranking cell route only carries series/comic.
        if ("short_play".equals(category) || "ai_series".equals(category)) {
            int genreIndex = 0;
            for (int i = 0; i < GENRES.length; i++) if (GENRES[i][2].equals(category)) genreIndex = i;
            String sort = "new".equals(board) ? "online_time" : "hot_score";
            String[] boardCheck = {"hot", "recommend", "new"};
            if (!java.util.Arrays.asList(boardCheck).contains(board))
                throw new IllegalArgumentException("该分类不支持此榜单");
            List<Series> out = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            int offset = 0;
            for (int page = 0; page < 12 && out.size() < limit; page++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("榜单请求已取消");
                BrowsePage batch = browse(genreIndex, "", sort, offset, 20);
                for (Series series : batch.items) if (seen.add(series.seriesId)) {
                    series.rank = out.size() + 1;
                    out.add(series);
                }
                if (!batch.hasMore || batch.nextOffset <= offset) break;
                offset = batch.nextOffset;
            }
            return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
        }
        List<Series> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int offset = 0;
        String session = UUID.randomUUID().toString();
        // session_id / rank_version are server-issued continuations: without
        // them the upstream repeats the first page (16-17 rows) instead of
        // advancing. Mirrors the desktop client's series ranking reader.
        String sessionId = "", rankVersion = "";
        // A full series board is ~99 rows over 10 pages. The old 6-page cap
        // truncated it at 50 no matter what limit the caller asked for.
        for (int page = 0; page < 20 && out.size() < limit; page++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("榜单请求已取消");
            Map<String, String> query = rankQuery(category, board, offset, session);
            if (!sessionId.isEmpty()) query.put("session_id", sessionId);
            if (!rankVersion.isEmpty()) query.put("rank_version", rankVersion);
            JSONObject reply = get("/reading/bookapi/bookmall/cell/change/v", query);
            RankPage batch = rankPage(reply, category, offset);
            for (Series series : batch.items) if (seen.add(series.seriesId)) {
                series.rank = out.size() + 1;
                out.add(series);
            }
            if (!batch.hasMore) break;
            offset = batch.nextOffset;
            JSONObject nextSession = rankContinuation(reply);
            sessionId = nextSession.optString("session_id", sessionId);
            rankVersion = nextSession.optString("rank_version", rankVersion);
            if (sessionId.length() > 1024 || rankVersion.length() > 1024) break;
        }
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /** Server-issued ranking continuation; data-level wins over cell_view-level. */
    static JSONObject rankContinuation(JSONObject reply) {
        JSONObject result = new JSONObject();
        JSONObject data = reply == null ? null : reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        for (String name : new String[]{"session_id", "rank_version"}) {
            String value = data != null ? data.optString(name, "") : "";
            if (value.isEmpty() && view != null) value = view.optString(name, "");
            if (!value.isEmpty()) {
                try { result.put(name, value); }
                catch (org.json.JSONException ignored) { return new JSONObject(); }
            }
        }
        return result;
    }

    /** Confirmed from the upstream ranking selector and live responses. */
    public static Map<String, String> rankQuery(String category, String board, int offset, String session) {
        String selected, sub;
        if ("series".equals(category)) {
            selected = "series_album";
            if ("recommend".equals(board)) sub = "series_album_hot_sc";
            else if ("new".equals(board)) sub = "series_album_new_rank";
            else throw new IllegalArgumentException("系列剧不支持该榜单");
        } else if ("comic".equals(category)) {
            selected = "comic_series_rank";
            if ("recommend".equals(board)) sub = "comic_series_hot_rank";
            else if ("hot".equals(board)) sub = "comic_series_hot_play";
            else if ("new".equals(board)) sub = "comic_series_new_rank";
            else throw new IllegalArgumentException("漫剧不支持该榜单");
        } else throw new IllegalArgumentException("不支持的榜单分类");
        Map<String, String> query = new LinkedHashMap<>();
        query.put("cell_id", "7470092475068071998");
        query.put("tab_type", "26");
        query.put("client_req_type", "2");
        query.put("client_template", "2");
        query.put("screen_width_px", "1350");
        query.put("selected_items", selected);
        query.put("sub_selected_items", sub);
        query.put("session_uuid", session);
        if (offset > 0) query.put("offset", String.valueOf(offset));
        return query;
    }

    public static final class RankPage {
        public final List<Series> items = new ArrayList<>();
        public int nextOffset;
        public boolean hasMore;
    }

    /** Parse one upstream page without losing its raw-row pagination cursor. */
    public static RankPage rankPage(JSONObject reply, String category, int offset) throws IOException {
        JSONObject data = reply == null ? null : reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        JSONArray cells = view == null ? null : view.optJSONArray("cell_data");
        if (reply == null || reply.optInt("code", -1) != 0 || cells == null)
            throw new IOException("榜单暂时无法读取");
        RankPage page = new RankPage();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int index = 0; index < cells.length(); index++) {
            JSONObject cell = cells.optJSONObject(index);
            Object raw = cell == null ? null : cell.opt("video_data");
            JSONObject video = raw instanceof JSONArray ? ((JSONArray) raw).optJSONObject(0)
                    : raw instanceof JSONObject ? (JSONObject) raw : null;
            Series series = Series.from(video);
            if (series == null) continue;
            if ("series".equals(category)) {
                String entry = seriesEntry(video.optString("jump_schema", ""));
                if (!entry.isEmpty() && !entry.equals(series.seriesId)) {
                    series.seriesId = entry;
                    // The ranking card describes the newest season; its entry opens season one.
                    series.episodeCount = 0;
                }
            }
            if (!seen.add(series.seriesId)) continue;
            JSONArray subtitles = video.optJSONArray("sub_title_list");
            if (subtitles != null) {
                StringBuilder joined = new StringBuilder();
                for (int label = 0; label < subtitles.length(); label++) {
                    JSONObject item = subtitles.optJSONObject(label);
                    String text = item == null ? "" : item.optString("content", "").trim();
                    if (!text.isEmpty()) {
                        if (joined.length() > 0) joined.append(" · ");
                        joined.append(text);
                    }
                }
                series.category = joined.toString();
            }
            JSONObject rec = video.optJSONObject("rec_text_item");
            if (rec != null) series.hot = rec.optString("RecommendText", series.hot);
            page.items.add(series);
        }
        // cell_view is authoritative, but some responses carry the pagination
        // fields on data instead. Read both before deciding the page is done.
        page.nextOffset = view.optInt("next_offset",
                data.optInt("next_offset", offset + cells.length()));
        boolean more = view.has("has_more") ? view.optBoolean("has_more", false)
                : data.optBoolean("has_more", false);
        page.hasMore = cells.length() > 0 && more && page.nextOffset > offset;
        return page;
    }

    /** Only the confirmed in-app route and a numeric series id can change the playback target. */
    private static String seriesEntry(String schema) {
        try {
            java.net.URI uri = new java.net.URI(schema);
            if (!"dragon8662".equals(uri.getScheme()) || !"videoDetail".equals(uri.getHost())) return "";
            String query = uri.getRawQuery();
            if (query == null) return "";
            for (String part : query.split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length != 2 || !"video_series_id".equals(java.net.URLDecoder.decode(pair[0], "UTF-8"))) continue;
                String id = java.net.URLDecoder.decode(pair[1], "UTF-8");
                return id.matches("[0-9]{1,32}") ? id : "";
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** 体裁 → 上游 req_scene / genre 值。 */
    public static final String[][] GENRES = {
            {"短剧", "default", "short_play"},
            {"漫剧", "comic_series", "comic_series"},
            {"AI短剧", "ai_series", "ai_series"},
    };

    /**
     * 取某体裁的实时筛选面板，返回主题列表 [[名称, id], ...]。
     *
     * 为什么必须动态取：
     *   主题 id（cate_xxx）是上游分配的，会随运营调整变化。
     *   硬编码一套 id 在短期内能用，但上游一改就全失效 ——
     *   实测硬编码的「玄幻 cate_7」在当前版本返回空列表，
     *   而面板里真实存在的主题是另一批 id。
     *
     * @param genreIndex GENRES 下标
     * @return 主题列表，首项固定是「全部」；失败时返回只含「全部」的列表
     */
    public List<String[]> themes(int genreIndex) throws IOException {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"全部", ""});
        String[] g = GENRES[Math.max(0, Math.min(genreIndex, GENRES.length - 1))];
        try {
            JSONObject sel = new JSONObject();
            sel.put("category_dim_epoch", new JSONArray());
            sel.put("online_time", new JSONArray());
            sel.put("gender", new JSONArray());
            sel.put("category_dim_role", new JSONArray());
            sel.put("genre", new JSONArray().put(g[2]));
            sel.put("sort", new JSONArray());
            sel.put("category_dim_theme", new JSONArray());

            JSONObject body = new JSONObject();
            body.put("filter_ids", "");
            body.put("req_scene", g[1]);
            body.put("offset", 0);
            body.put("limit", 1);
            body.put("need_selector_panel", true);
            body.put("req_type", "default");
            body.put("client_req_type", 3);
            body.put("select_items", sel);
            body.put("session_id", "");

            JSONObject j = post("/reading/distribution/category/landpage/v", body.toString());
            JSONObject data = j.optJSONObject("data");
            JSONArray rows = data == null ? null : data.optJSONArray("selector_rows");
            Log.d(TAG, "themes: selector_rows=" + (rows == null ? "null" : rows.length()));
            if (rows == null) {
                return out;
            }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                String type = row.optString("type");
                String rn = row.optString("row_name");
                JSONArray items = row.optJSONArray("items");
                Log.d(TAG, "  row[" + i + "] type=" + type + " name=" + rn
                        + " items=" + (items == null ? 0 : items.length()));
                // 只取主题那一行
                if (!"category_dim_theme".equals(type)) {
                    continue;
                }
                if (items == null) {
                    continue;
                }
                for (int k = 0; k < items.length() && out.size() < 24; k++) {
                    JSONObject it = items.optJSONObject(k);
                    if (it == null) {
                        continue;
                    }
                    String name = it.optString("show_name", "");
                    String id = it.optString("selector_item_id", "");
                    if (!name.isEmpty() && !id.isEmpty()) {
                        out.add(new String[]{name, id});
                    }
                }
                break;
            }
        } catch (org.json.JSONException e) {
            throw new IOException("筛选面板解析失败", e);
        }
        return out;
    }

    /**
     * 分类浏览（首页内容流的主力接口）。
     *
     * 比推荐流强的地方：能按体裁/主题/设定/背景/排序/受众/时间筛选，
     * 返回里带分类标签、评分、播放量、上线时间，能做出「按题材找片」的体验。
     *
     * @param genreIndex GENRES 的下标
     * @param theme      主题 id（如 cate_755），空表示不限
     * @param sort       online_time / hot_score / hot_collect
     * @param offset     偏移
     * @param limit      一页条数（上游一般最多 18）
     */
    public BrowsePage browse(int genreIndex, String theme, String sort,
                               int offset, int limit) throws IOException {
        String[] g = GENRES[Math.max(0, Math.min(genreIndex, GENRES.length - 1))];
        try {
            JSONObject sel = new JSONObject();
            sel.put("category_dim_epoch", new JSONArray());
            sel.put("online_time", new JSONArray());
            sel.put("gender", new JSONArray());
            sel.put("category_dim_role", new JSONArray());
            sel.put("genre", new JSONArray().put(g[2]));
            sel.put("sort", new JSONArray().put(sort == null ? "online_time" : sort));
            sel.put("category_dim_theme",
                    theme == null || theme.isEmpty()
                            ? new JSONArray() : new JSONArray().put(theme));

            JSONObject body = new JSONObject();
            body.put("filter_ids", "");
            body.put("req_scene", g[1]);
            body.put("offset", offset);
            body.put("need_selector_panel", false);
            body.put("limit", limit);
            body.put("select_items", sel);
            body.put("session_id", "");
            body.put("req_type", "only_content");
            body.put("client_req_type", 3);

            return browsePage(post("/reading/distribution/category/landpage/v", body.toString()), offset, limit);
        } catch (org.json.JSONException e) {
            throw new IOException("请求构造失败", e);
        }
    }

    public static final class BrowsePage {
        public final List<Series> items;
        public final int nextOffset;
        public final boolean hasMore;

        private BrowsePage(List<Series> items, int nextOffset, boolean hasMore) {
            this.items = items;
            this.nextOffset = nextOffset;
            this.hasMore = hasMore;
        }
    }

    static BrowsePage browsePage(JSONObject response, int offset, int limit) throws IOException {
        JSONObject data = response.optJSONObject("data");
        if (response.optInt("code", response.optInt("status_code", 0)) != 0 || data == null) {
            throw new IOException("片单暂时不可用");
        }
        JSONArray rows = data.optJSONArray("video_data");
        List<Series> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int rowCount = rows == null ? 0 : rows.length();
        for (int i = 0; i < rowCount; i++) {
            JSONObject row = rows.optJSONObject(i);
            Series series = Series.from(row);
            if (series == null || !seen.add(series.seriesId)) continue;
            series.category = categoriesOf(row);
            series.premiere = tagText(row);
            items.add(series);
        }
        int nextOffset = data.optInt("next_offset", offset + rowCount);
        boolean hasMore = rowCount > 0 && nextOffset > offset
                && data.optBoolean("has_more", rowCount >= limit);
        return new BrowsePage(items, nextOffset, hasMore);
    }

    /** 从 category_schema 里抽分类名（形如 [{"name":"玄幻"},...]）。 */
    private static String categoriesOf(JSONObject o) {
        String raw = o.optString("category_schema", "");
        if (raw.isEmpty()) {
            // 兜底：sub_title_list 里的纯文本标签
            JSONArray subs = o.optJSONArray("sub_title_list");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject s = subs.optJSONObject(i);
                    String c = s == null ? "" : s.optString("content", "");
                    if (!c.isEmpty() && !c.contains("万") && !c.endsWith("集")
                            && !c.contains("播放") && !c.equals("今日上新")) {
                        return c;
                    }
                }
            }
            return "";
        }
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(raw);
        while (m.find() && names.size() < 3) {
            names.add(m.group(1));
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(n);
        }
        return sb.toString();
    }

    private static String tagText(JSONObject o) {
        JSONObject tag = o.optJSONObject("tag_info");
        return tag == null ? "" : tag.optString("text", "");
    }

    /** 一页推荐流。 */
    public static final class FeedPage {
        public String session = "";
        public int offset;
        public boolean hasMore;
        public final List<Series> items = new ArrayList<>();
    }

    /** 剧集条目（推荐流 / 榜单 / 搜索 / 分类浏览共用）。 */
    public static final class Series {
        public String seriesId = "";
        public String title = "";
        public String cover = "";
        public String intro = "";
        public int episodeCount;
        public int rank;
        public String hot = "";
        /** 分类标签，如「玄幻 · 逆袭」。 */
        public String category = "";
        /** 角标文字，如「今日上新」。 */
        public String premiere = "";

        /** 从上游条目构造；没有 series_id 的返回 null（取不了流）。 */
        public static Series from(JSONObject o) {
            if (o == null) {
                return null;
            }
            String sid = o.optString("series_id", "");
            if (sid.isEmpty()) {
                sid = o.optString("book_id", "");
            }
            String t = o.optString("title", "");
            if (t.isEmpty()) {
                t = o.optString("series_title", "");
            }
            if (sid.isEmpty() || t.isEmpty()) {
                return null;
            }
            Series s = new Series();
            s.seriesId = sid;
            s.title = t;
            s.cover = o.optString("cover", "");
            s.intro = o.optString("video_desc", "");
            if (s.intro.isEmpty()) {
                s.intro = o.optString("series_intro", "");
            }
            s.episodeCount = o.optInt("episode_cnt", 0);
            s.hot = o.optString("rec_text", "");
            // 推荐流的条目带 tags 数组（如 现代 / 马甲文 / 系统），转成分类标签显示。
            JSONArray tags = o.optJSONArray("tags");
            if (tags != null) {
                StringBuilder tagText = new StringBuilder();
                for (int i = 0; i < tags.length() && tagText.length() < 20; i++) {
                    String tag = tags.optString(i, "").trim();
                    if (tag.isEmpty()) continue;
                    if (tagText.length() > 0) tagText.append(" · ");
                    tagText.append(tag);
                }
                if (tagText.length() > 0) s.category = tagText.toString();
            }
            if (s.category.isEmpty()) s.category = categoriesOf(o);
            return s;
        }
    }

    /** 搜索。实测必须带已注册的 iid，否则 100103 PARAM_INVALID。 */
    public JSONObject search(String query) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("query", query);
        q.put("tab_name", "feed");
        q.put("search_source", "1");
        q.put("offset", "0");
        q.put("count", "0");
        q.put("use_correct", "true");
        return get("/reading/bookapi/search/tab/v", q);
    }

    /** 季发现用的有界搜索，搜索结果仅作为待核对官方详情的候选。 */
    public List<Series> seasonSearch(String query) throws IOException {
        return seasonSearch(query, 4);
    }

    public List<Series> seasonSearch(String query, int maxPages) throws IOException {
        return SeasonSearch.find(query, q -> get("/reading/bookapi/search/tab/v", q), maxPages);
    }

    /**
     * 官方「系列剧」单元：plan/v 里 cell_name=系列剧（或 show_type=547）的 video_data。
     * 原版 App 的选集面板就读这里，一项带 season_index / episode_cnt / 热度，不需要搜索。
     * 少了 from=single_col_same_ip_series 会被风控挡下（code 101116）。
     */
    public JSONArray seasonCell(String seriesId) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("scene", "10");
        q.put("book_id", seriesId);
        q.put("filter_ids", seriesId);
        q.put("offset", "0");
        q.put("current_chapter_num", "0");
        q.put("total_chapter_num", "0");
        q.put("bookstore_tab", "0");
        q.put("bookstore_tab_type", "0");
        q.put("search_middle_page_version", "0");
        q.put("is_horizontal_screen", "false");
        q.put("new_search_middle_page", "false");
        q.put("from", "single_col_same_ip_series");
        JSONObject raw = get("/reading/bookapi/plan/v", q);
        if (raw == null || raw.optInt("code", 0) != 0) return new JSONArray();
        JSONArray cells = raw.optJSONArray("data");
        JSONArray rows = new JSONArray();
        if (cells == null) return rows;
        for (int i = 0; i < cells.length(); i++) {
            JSONObject cell = cells.optJSONObject(i);
            if (cell == null) continue;
            boolean seriesCell = "系列剧".equals(cell.optString("cell_name", ""))
                    || cell.optInt("show_type", 0) == 547;
            if (!seriesCell) continue;
            JSONArray videos = cell.optJSONArray("video_data");
            if (videos == null) continue;
            for (int k = 0; k < videos.length(); k++) {
                JSONObject row = videos.optJSONObject(k);
                if (row == null) continue;
                String sid = row.optString("series_id", "");
                if (!sid.isEmpty() && sid.matches("\\d{8,24}")) rows.put(row);
            }
        }
        return rows;
    }

    /** 官方季身份；批量响应可省略集列表，匹配成员由仓库补单剧详情。 */
    public Map<String, SeasonMatcher.Metadata> seasonDetails(List<String> seriesIds) throws IOException {
        Map<String, SeasonMatcher.Metadata> out = new LinkedHashMap<>();
        if (seriesIds == null) throw SeasonMatcher.unavailable();
        List<String> ids = new ArrayList<>(); java.util.Set<String> seen = new java.util.HashSet<>();
        for (String id : seriesIds) {
            if (!SeasonMatcher.validId(id)) throw SeasonMatcher.unavailable();
            if (seen.add(id)) ids.add(id);
        }
        for (int start = 0; start < ids.size(); start += META_BATCH) {
            List<String> batch = ids.subList(start, Math.min(start + META_BATCH, ids.size()));
            JSONObject raw = post("/novel/player/multi_video_detail/v1/", episodesBody(join(batch)));
            JSONObject data = raw.optJSONObject("data");
            if (raw.optInt("code", 0) != 0 || data == null) throw SeasonMatcher.unavailable();
            for (String sid : batch) {
                JSONObject entry = data.optJSONObject(sid);
                JSONObject video = entry == null ? null : entry.optJSONObject("video_data");
                out.put(sid, SeasonMatcher.Metadata.fromIdentity(sid, video));
            }
        }
        return out;
    }
    /**
     * 剧集列表。
     *
     * 接口是 POST /novel/player/multi_video_detail/v1/，不是 episodes/v1/
     * （后者 404）。biz_param 的字段与桌面端一致，少一个都可能拿不到 video_list。
     */
    public JSONObject episodes(String seriesId) throws IOException {
        JSONObject raw = post("/novel/player/multi_video_detail/v1/", episodesBody(seriesId));
        recordFirstVid(seriesId, raw);
        return raw;
    }

    /**
     * 构造 multi_video_detail 的请求体。
     *
     * series_id 支持**英文逗号拼接批量**：一次最多 20 个，30 个会被判
     * PARAM_INVALID（与桌面端 get_episodes_batch 的实测结论一致）。
     */
    private static String episodesBody(String seriesIds) throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", false);
            biz.put("need_mp4_align", false);
            biz.put("screen_width_px", "900");
            biz.put("source", 7);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("series_id", seriesIds);
            return body.toString();
        } catch (org.json.JSONException e) {
            throw new IOException("请求构造失败", e);
        }
    }

    /** 一批最多拼多少个 series_id。30 个会被上游判参数错误。 */
    private static final int META_BATCH = 20;

    /** 剧集元数据（收藏列表补标题/封面用）。 */
    public static final class SeriesMeta {
        public String seriesId = "";
        public String title = "";
        public String cover = "";
        public int episodeCount;
    }

    /**
     * 批量取剧集元数据：标题 / 封面 / 集数。
     *
     * 为什么需要：云端书架接口（bookshelf/video/list/v）**只回 series_id**，
     * 没有标题和封面。不补齐的话收藏页只能显示一串数字。
     *
     * 取不到的系列不出现在返回 map 里（上游对部分 id 会回空 video_data），
     * 调用方按「没有元数据」处理即可，不影响其它条目。
     */
    public Map<String, SeriesMeta> seriesMeta(List<String> seriesIds) throws IOException {
        Map<String, SeriesMeta> out = new LinkedHashMap<>();
        if (seriesIds == null || seriesIds.isEmpty()) {
            return out;
        }
        // 去重 + 过滤明显非法 id，避免一个坏 id 让整批失败
        List<String> ids = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String s : seriesIds) {
            if (s == null || !s.matches("[0-9]{8,24}") || !seen.add(s)) {
                continue;
            }
            ids.add(s);
        }
        for (int from = 0; from < ids.size(); from += META_BATCH) {
            List<String> batch = ids.subList(from, Math.min(from + META_BATCH, ids.size()));
            JSONObject j;
            try {
                j = post("/novel/player/multi_video_detail/v1/", episodesBody(join(batch)));
            } catch (IOException e) {
                Log.w(TAG, "批量取元数据失败（跳过这一批）: " + e.getMessage());
                continue;
            }
            JSONObject data = j.optJSONObject("data");
            if (data == null) {
                continue;
            }
            for (String sid : batch) {
                JSONObject node = data.optJSONObject(sid);
                if (node == null) {
                    continue;
                }
                JSONObject vd = node.optJSONObject("video_data");
                if (vd == null) {
                    vd = node;
                }
                SeriesMeta m = new SeriesMeta();
                m.seriesId = sid;
                m.title = vd.optString("series_title", "");
                m.cover = vd.optString("series_cover", "");
                m.episodeCount = vd.optInt("episode_cnt", 0);
                // 系列封面偶尔为空，退到第一集的封面（竖版海报）
                if (m.cover.isEmpty()) {
                    JSONArray vl = vd.optJSONArray("video_list");
                    if (vl != null) {
                        for (int i = 0; i < vl.length(); i++) {
                            JSONObject e = vl.optJSONObject(i);
                            String c = e == null ? "" : e.optString("episode_cover",
                                    e.optString("cover", ""));
                            if (!c.isEmpty()) {
                                m.cover = c;
                                break;
                            }
                        }
                    }
                }
                if (!m.title.isEmpty() || !m.cover.isEmpty()) {
                    out.put(sid, m);
                }
            }
        }
        return out;
    }

    private static String join(List<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String s : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    /**
     * 解析集列表，返回 [{vid, num, title}, ...]，按集号升序。
     *
     * 响应结构（实测 2026-11-03）：
     *   data[series_id].video_data.video_list[] → {vid, vid_index, title}
     * 注意是 data 以 **series_id 为键**再套 video_data，不是 data.video_list。
     * 拿不到 vid 的条目直接丢掉（没有 vid 就取不了流）。
     */
    public static JSONArray parseEpisodes(JSONObject resp, String seriesId) {
        JSONArray out = new JSONArray();
        JSONObject data = resp == null ? null : resp.optJSONObject("data");
        if (data == null) {
            return out;
        }
        JSONObject node = data.optJSONObject(seriesId);
        if (node == null && data.length() > 0) {
            // 兼容：偶尔键不是 series_id 本身
            java.util.Iterator<String> it = data.keys();
            if (it.hasNext()) {
                node = data.optJSONObject(it.next());
            }
        }
        if (node == null) {
            return out;
        }
        JSONObject vd = node.optJSONObject("video_data");
        if (vd == null) {
            vd = node;
        }
        JSONArray list = vd.optJSONArray("video_list");
        if (list == null) {
            return out;
        }
        java.util.List<JSONObject> tmp = new java.util.ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String vid = o.optString("vid", "");
            if (vid.isEmpty()) {
                vid = o.optString("video_id", "");
            }
            if (vid.isEmpty()) {
                continue;
            }
            JSONObject item = new JSONObject();
            try {
                item.put("vid", vid);
                item.put("num", o.optInt("vid_index", i + 1));
                item.put("title", o.optString("title", ""));
                tmp.add(item);
            } catch (Exception ignored) {
            }
        }
        // 按集号排序：上游返回顺序不保证
        java.util.Collections.sort(tmp, (a, b) ->
                Integer.compare(a.optInt("num"), b.optInt("num")));
        for (JSONObject o : tmp) {
            out.put(o);
        }
        return out;
    }

    /**
     * 取流。**必须带 need_all_video_definition=1**，否则只回一档 360p。
     *
     * 实测（MuMu / 2026-11-03）：参数生效的前提是 iid 为服务端注册过的值。
     * 用随机 iid 时同一个请求返回 video_list=[] 且 auto_definition=360p，
     * 换成已注册身份后立刻回 5 档（360p~1080p，全 bytevc1）。
     */
    public JSONObject videoModel(String vid) throws IOException {
        // 上游 PlaybackRouteHealth 的思路：某个 host 取流失败/空包就冷却（60s 起翻倍，最长 30 分钟），
        // 后续优先试别的 host；一次成功就清零该 host 的记录。不再对着同一个被限流的 host 原地重试。
        IOException lastHostError = null;
        for (String host : PlaybackHosts.order()) {
            HOST_OVERRIDE.set(host);
            try {
                JSONObject result = oldModelRoutes(vid);
                if (result != null) {
                    PlaybackHosts.success(host);
                    return result;
                }
                PlaybackHosts.failure(host);
                cn.hongguo.tv.util.DiagLog.log("host-fail", "host=" + host);
            } catch (IOException hostError) {
                lastHostError = hostError;
                PlaybackHosts.failure(host);
                cn.hongguo.tv.util.DiagLog.log("host-error", "host=" + host + " err=" + hostError.getMessage());
            } finally {
                HOST_OVERRIDE.remove();
            }
        }
        JSONObject result = null;
        if (lastHostError != null && lastHostError.getMessage() != null
                && (lastHostError.getMessage().contains("登录态已失效")
                || lastHostError.getMessage().contains("播放暂时受限"))) {
            throw lastHostError;
        }
        // 旧路由全是 200 空包：常见原因是账号登录时用的是随包设备身份，而后来 V5 注册的新设备
        // 身份被优先带上了（登录态和本机设备对不上）。换回随包身份再试一次取流；成功就记住，
        // 以后所有请求都用随包身份（别再让新注册的 device id 把登录态冲掉）。
        BUNDLED_REQUEST.set(Boolean.TRUE);
        try {
            result = oldModelRoutes(vid);
        } finally {
            BUNDLED_REQUEST.remove();
        }
        if (result != null) {
            try {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(K_USE_BUNDLED, true)
                        .putString(K_IID, DEV_IID).putString(K_CDID, DEV_CDID).apply();
            } catch (Throwable ignored) { }
            return result;
        }
        // 上游现在只给走 SDK v5（X-Medusa）会话的客户端发播放地址。
        try {
            return v5VideoModel(vid);
        } catch (IOException v5Error) {
            throw new IOException("取流失败：旧取流接口返回空响应（登录态和本机设备对不上，"
                    + "可去「我的」重新扫码登录），" + v5Error.getMessage());
        }
    }

    /** 三条旧取流路由（player/v1 → video_tab/multi → video_tab/video_model → 批量接口）。 */
    private JSONObject oldModelRoutes(String vid) throws IOException {
        JSONObject modern = null;
        try {
            modern = multiVideoModel(vid);
        } catch (IOException ignored) {
        }
        if (modern != null) {
            int code = modern.optInt("code", 0);
            if (code==401||code==403||code==8||code==1001) throw new IOException("手机登录态已失效，请重新登录后播放");
            if (code==110001||code==100001||code==100002) throw new IOException("手机播放暂时受限，请稍后重试");
            if (findVideoModel(modern, vid) != null) return modern;
        }
        // 桌面端（hg-fork）的回退顺序：video_tab/multi_video_model → video_tab/video_model → multi_video_model。
        try {
            JSONObject tabMulti = videoTabMultiModel(vid);
            if (tabMulti != null && findVideoModel(tabMulti, vid) != null) return tabMulti;
        } catch (IOException ignored) {
        }
        JSONObject j = null;
        Map<String, String> q = new LinkedHashMap<>();
        q.put("video_id", vid);
        q.put("need_all_video_definition", "1");
        for (int attempt = 0; attempt < 2 && j == null; attempt++) {
            try {
                j = get("/reading/bookapi/video_tab/video_model/v1/", q);
            } catch (IOException ignored) {
            }
        }
        if (j != null && trackCount(j) >= 2) return j;
        JSONObject plain = plainMultiVideoModel(vid);
        if (plain != null) {
            int plainCode = plain.optInt("code", 0);
            if (plainCode==401||plainCode==403||plainCode==8||plainCode==1001) throw new IOException("手机登录态已失效，请重新登录后播放");
            if (findVideoModel(plain, vid) != null) return plain;
        }
        return null;
    }

    /**
     * 桌面端回退路由：GET /reading/bookapi/video_tab/multi_video_model/v1/。
     *
     * <p>桌面版在 player/v1 返回 200 空包时会走这条；TV 之前只有更老的
     * video_tab/video_model。响应里 video_model 可能在 data.video_model_data[vid]
     * 或 data[vid] 下，这里统一包回 videoModel() 期望的形态。</p>
     */
    private JSONObject videoTabMultiModel(String vid) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("video_id", vid);
        q.put("video_id_type", "0");
        q.put("device_level", "1");
        q.put("need_all_video_definition", "1");
        q.put("need_mp4_align", "0");
        q.put("use_os_player", "0");
        q.put("video_platform", "1024");
        q.put("source", "0");
        q.put("from_video_id", "");
        JSONObject raw = get("/reading/bookapi/video_tab/multi_video_model/v1/", q);
        JSONObject data = raw == null ? null : raw.optJSONObject("data");
        if (data == null) return null;
        JSONObject rows = data.optJSONObject("video_model_data");
        if (rows == null) rows = data;
        JSONObject entry = rows.optJSONObject(vid);
        if (entry == null) return null;
        JSONObject model = entry.optJSONObject("video_model");
        if (model == null) {
            String text = entry.optString("video_model", "");
            if (!text.isEmpty()) {
                try { model = new JSONObject(text); } catch (Exception ignored) { }
            }
        }
        if (model == null) return null;
        JSONObject item = new JSONObject();
        JSONObject dataOut = new JSONObject();
        JSONObject wrapper = new JSONObject();
        try {
            item.put("video_model", model);
            dataOut.put(vid, item);
            wrapper.put("code", 0);
            wrapper.put("data", dataOut);
        } catch (Exception error) {
            throw new IOException("取流响应格式异常");
        }
        return wrapper;
    }
    /** 旧路由全空时的最后一条路：SDK v5 取流。 */
    private JSONObject v5VideoModel(String vid) throws IOException {
        java.io.File trace = null;
        try {
            java.io.File dir = context.getExternalFilesDir(null);
            if (dir != null) trace = new java.io.File(dir, "v5.log");
        } catch (Exception ignored) {
        }
        JSONObject model;
        try {
            model = cn.hongguo.tv.v5.V5Client.videoModel(context, vid, trace);
        } catch (IOException error) {
            trace(trace, "v5 failed " + error.getMessage());
            throw new IOException("取流失败：" + error.getMessage());
        }
        trace(trace, "v5 ok vid=" + vid);
        JSONObject item = new JSONObject();
        JSONObject data = new JSONObject();
        JSONObject wrapper = new JSONObject();
        try {
            item.put("video_model", model);
            data.put(vid, item);
            wrapper.put("code", 0);
            wrapper.put("data", data);
        } catch (org.json.JSONException error) {
            throw new IOException("v5 响应格式异常");
        }
        return wrapper;
    }

    private void trace(java.io.File file, String line) {
        if (file == null) return;
        try (java.io.FileWriter writer = new java.io.FileWriter(file, true)) {
            writer.write(System.currentTimeMillis() + " " + line + "\n");
        } catch (Exception ignored) {
        }
    }

    /** 批量取流接口。biz_param 的字段与桌面端一致，少一个都可能只回单档。 */
    private JSONObject multiVideoModel(String vid) throws IOException {
        org.json.JSONObject biz = new org.json.JSONObject();
        try {
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 1024);
            org.json.JSONObject map = new org.json.JSONObject();
            map.put("1004", new org.json.JSONArray().put(vid));
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("mixed_video_id_map", map);
            body.put("dr_scene", "player");
            JSONObject j = post("/novel/player/multi_video_model/player/v1", body.toString());
            Log.d(TAG, "multiVideoModel " + vid + " code=" + j.optInt("code")
                    + " tracks=" + trackCount(j));
            return j;
        } catch (Exception e) {
            Log.w(TAG, "multiVideoModel 失败，保留 GET 结果", e);
            return new JSONObject();
        }
    }

    /** Desktop-compatible batch route: /novel/player/multi_video_model/v1/. */
    private JSONObject plainMultiVideoModel(String vid) {
        try {
            org.json.JSONObject biz = new org.json.JSONObject();
            biz.put("detail_page_version", 0);
            biz.put("device_level", 3);
            biz.put("disable_digg_stat", false);
            biz.put("disable_video_relate_book", false);
            biz.put("need_all_video_definition", true);
            biz.put("need_mp4_align", false);
            biz.put("use_os_player", false);
            biz.put("use_server_dns", false);
            biz.put("video_platform", 1024);
            org.json.JSONObject map = new org.json.JSONObject();
            map.put("1", new org.json.JSONArray().put(vid));
            org.json.JSONObject body = new org.json.JSONObject();
            body.put("biz_param", biz);
            body.put("mixed_video_id_map", map);
            JSONObject j = post("/novel/player/multi_video_model/v1/", body.toString());
            Log.d(TAG, "plainMultiVideoModel " + vid + " code=" + j.optInt("code")
                    + " tracks=" + trackCount(j));
            return j;
        } catch (Exception e) {
            Log.w(TAG, "plainMultiVideoModel 失败", e);
            return new JSONObject();
        }
    }

    /**
     * 数出响应里有多少档清晰度。
     *
     * 两个接口的外层结构不同：GET 是 data.video_model（JSON 字符串），
     * POST 是 data.<vid>.video_model（同样是字符串）。所以先按 vid 找，
     * 再按固定字段名找。
     */
    static int trackCount(JSONObject resp) {
        JSONObject vm = findVideoModel(resp, null);
        if (vm == null) {
            return 0;
        }
        Object list = vm.opt("video_list");
        return list instanceof org.json.JSONArray ? ((org.json.JSONArray) list).length() : 0;
    }

    /** 在响应里定位 video_model 对象，兼容「字符串包裹」和「按 vid 分桶」两种形态。 */
    public static JSONObject findVideoModel(JSONObject resp, String vid) {
        if (resp == null) {
            return null;
        }
        JSONObject data = resp.optJSONObject("data");
        if (data == null) {
            return null;
        }
        JSONObject node = data;
        JSONObject typed = data.optJSONObject("1004");
        if (typed != null) node = typed;
        if (vid != null && node.optJSONObject(vid) != null) {
            node = node.optJSONObject(vid);
        }
        Object raw = node.opt("video_model");
        if (raw instanceof JSONObject) {
            return (JSONObject) raw;
        }
        if (raw instanceof String && !((String) raw).isEmpty()) {
            try {
                return new JSONObject((String) raw);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * PC-client parity: some models pin ByteVC2 file ids that TVs cannot decode.
     * The model carries an official signed fallback_api; drop force_fids and ask
     * for codec_type=1 to obtain the compatible (H.264/HEVC) rendition.
     * No website path is used.
     */
    public JSONObject compatibleVideoModel(JSONObject model, String vid) throws IOException {
        if (model == null) return null;
        String fallback = model.optString("fallback_api", "");
        if (fallback.isEmpty()) {
            JSONObject data = model.optJSONObject("data");
            if (data != null) fallback = data.optString("fallback_api", "");
        }
        if (fallback.isEmpty()) return null;
        java.net.URI uri;
        try { uri = java.net.URI.create(fallback); } catch (IllegalArgumentException error) { return null; }
        String host = uri.getHost();
        if (host == null || !(host.equals("snssdk.com") || host.endsWith(".snssdk.com")
                || host.equals("bytedance.com") || host.endsWith(".bytedance.com"))) return null;
        java.util.List<String> pairs = new java.util.ArrayList<>();
        String query = uri.getRawQuery();
        if (query != null) {
            for (String part : query.split("&")) {
                if (part.isEmpty()) continue;
                String key = part;
                int eq = part.indexOf('=');
                if (eq >= 0) key = part.substring(0, eq);
                if ("force_fids".equals(key) || "codec_type".equals(key)) continue;
                pairs.add(part);
            }
        }
        pairs.add("codec_type=1");
        StringBuilder joined = new StringBuilder();
        for (String pair : pairs) {
            if (joined.length() > 0) joined.append('&');
            joined.append(pair);
        }
        String endpoint = uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath() + "?" + joined;
        Http.Response response = Http.get(endpoint, headers(false), signerAdapter);
        if (!response.ok() || response.body == null || response.body.isEmpty()) return null;
        JSONObject payload;
        try { payload = new JSONObject(response.body); } catch (org.json.JSONException error) { return null; }
        if (payload.optInt("code", -1) != 0) return null;
        JSONObject info = payload.optJSONObject("video_info");
        if (info == null || info.optInt("code", -1) != 0) return null;
        JSONObject data = info.optJSONObject("data");
        if (data == null) return null;
        try {
        // The compatible model may deliver base64 URL envelopes plus a per-model
        // key_seed. Decode them exactly as the desktop provider does; otherwise
        // the downloader receives ciphertext instead of an https URL.
        String seed = data.optString("key_seed", model.optString("key_seed", ""));
        if (!seed.isEmpty()) {
            org.json.JSONArray rows = data.optJSONArray("video_list");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    for (String field : new String[]{"main_url", "backup_url_1", "backup_url",
                            "backup_url_2", "backup_url_3"}) {
                        String value = row.optString(field, "");
                        if (value.isEmpty() || value.startsWith("http")) continue;
                        String plain = PlaybackUrlCodec.decode(value, seed);
                        if (plain != null) row.put(field, plain);
                    }
                }
            }
        }
        } catch (org.json.JSONException error) { return null; }
        return data;
    }
}
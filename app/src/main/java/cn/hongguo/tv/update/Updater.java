package cn.hongguo.tv.update;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 更新检查。
 *
 * 为什么不走 Android 那套「静默下载安装」：
 *   1. 需要 REQUEST_INSTALL_PACKAGES 权限，用户还得手动允许「未知来源」；
 *   2. 电视盒子上这条路径经常被厂商 ROM 拦掉；
 *   3. 我们的安装包是自己构建的，走系统浏览器/下载器交给用户点一下
 *      更透明，也避免了「提示正在安装然后失败」。
 *   所以这里只做「检查 + 打开下载页」。
 *
 * 数据源与桌面端一致：Release 里的静态 latest.json。多镜像按速度排序，
 * 每个 6 秒超时——国内直连 GitHub 实测要 19 秒，镜像 1.5~3 秒。
 * 镜像只是传输通道，内容仍是 GitHub 上那份；安装包另有 sha256，
 * 多挂几个镜像不引入信任问题。
 */
public final class Updater {

    private static final String TAG = "HgUpdate";

    private static final String REPO = "sycy1092/hongguo-tv";
    private static final String GH_LATEST =
            "https://github.com/" + REPO + "/releases/latest/download/latest.json";

    /** 镜像顺序按实测速度排（v4 最快）。 */
    private static final String[] LATEST_URLS = {
            "https://v4.gh-proxy.org/" + GH_LATEST,
            "https://gh-proxy.org/" + GH_LATEST,
            "https://v6.gh-proxy.org/" + GH_LATEST,
            "https://gh-proxy.com/" + GH_LATEST,
            GH_LATEST,
    };

    private static final String PAGE_URL =
            "https://github.com/" + REPO + "/releases/latest";

    private static final int TIMEOUT = 6000;
    static final long MAX_APK_BYTES = 256L * 1024 * 1024;

    private Updater() {
    }

    /** 检查结果。 */
    public static final class Result {
        public boolean ok;
        public String current;
        public String latest;
        public boolean updateAvailable;
        public String notes = "";
        public String pageUrl = PAGE_URL;
        /** APK 直链（GitHub 原始地址，下载时会套加速镜像）。 */
        public String apkUrl = "";
        /** 发布时算的 sha256，下载完必须核对。 */
        public String sha256 = "";
        public long size;
        public String error = "";

        /** 给人看的一行话。 */
        public String message() {
            if (!ok) {
                return "检查更新失败：" + error;
            }
            if (!updateAvailable) {
                return "已是最新版本 " + current;
            }
            return "发现新版本 " + latest + "（当前 " + current + "）";
        }
    }

    /** 在后台线程调用。 */
    public static Result check(Context ctx) {
        String current = localVersion(ctx);
        for (String mirror : LATEST_URLS) {
            try {
                String body = httpGet(mirror);
                if (body == null || body.isEmpty()) continue;
                Result result = parseFeed(current, new JSONObject(body));
                if (result.ok) return result;
            } catch (Exception e) {
                Log.d(TAG, "更新镜像无法读取");
            }
        }
        Result result = new Result();
        result.current = current;
        result.error = "无法读取有效的 TV 更新信息";
        return result;
    }

    static Result parseFeed(String current, JSONObject j) {
        Result r = new Result();
        r.current = current;
        r.error = "更新信息格式异常";
        JSONObject platforms = j.optJSONObject("platforms");
        JSONObject tv = platforms == null ? null : platforms.optJSONObject(TV_KEY);
        if (tv == null) return r;
        String latest = tv.optString("version", "");
        String apkUrl = tv.optString("url", "");
        String sha256 = tv.optString("sha256", "");
        long size = tv.optLong("size", 0);
        if (!validVersion(latest) || !sha256.matches("[0-9a-fA-F]{64}")
                || tv.optInt("versionCode", 0) <= 0 || size <= 0 || size > MAX_APK_BYTES) return r;
        String expectedUrl = "https://github.com/" + REPO + "/releases/download/v" + latest
                + "/hongguo-tv-" + latest + ".APK";
        if (!expectedUrl.equals(apkUrl)) return r;
        r.ok = true;
        r.error = "";
        r.latest = latest;
        r.notes = tv.optString("notes", j.optString("notes", ""));
        r.updateAvailable = compare(latest, r.current) > 0;
        r.apkUrl = apkUrl;
        r.sha256 = sha256;
        r.size = size;
        return r;
    }

    static boolean validVersion(String version) {
        return version != null && version.matches("[0-9]{1,9}[.][0-9]{1,9}[.][0-9]{1,9}");
    }

    /** TV 端在 latest.json 里的平台 key。 */
    private static final String TV_KEY = "android-tv";

    /** 手机版在 latest.json 里的平台 key。 */
    private static final String PHONE_KEY = "android-phone";

    /** 手机版：后台线程调用，读 latest.json 的 android-phone。 */
    public static Result checkPhone(Context ctx) {
        String current = localVersion(ctx);
        for (String mirror : LATEST_URLS) {
            try {
                String body = httpGet(mirror);
                if (body == null || body.isEmpty()) continue;
                Result result = parsePhoneFeed(current, new JSONObject(body));
                if (result.ok) return result;
            } catch (Exception e) {
                Log.d(TAG, "更新镜像无法读取");
            }
        }
        Result result = new Result();
        result.current = current;
        result.error = "无法读取有效的手机更新信息";
        return result;
    }

    static Result parsePhoneFeed(String current, JSONObject j) {
        Result r = new Result();
        r.current = current;
        r.error = "更新信息格式异常";
        JSONObject platforms = j.optJSONObject("platforms");
        JSONObject phone = platforms == null ? null : platforms.optJSONObject(PHONE_KEY);
        if (phone == null) return r;
        String latest = phone.optString("version", "");
        String apkUrl = phone.optString("url", "");
        String sha256 = phone.optString("sha256", "");
        long size = phone.optLong("size", 0);
        if (!validVersion(latest) || !sha256.matches("[0-9a-fA-F]{64}")
                || phone.optInt("versionCode", 0) <= 0 || size <= 0 || size > MAX_APK_BYTES) return r;
        String prefix = "https://github.com/" + REPO + "/releases/download/v";
        if (!apkUrl.startsWith(prefix) || !apkUrl.endsWith("/hongguo-phone-" + latest + ".APK")) return r;
        r.ok = true;
        r.error = "";
        r.latest = latest;
        r.notes = phone.optString("notes", j.optString("notes", ""));
        r.updateAvailable = compare(latest, current) > 0;
        r.apkUrl = apkUrl;
        r.sha256 = sha256;
        r.size = size;
        return r;
    }

    /** 打开下载页。电视上通常没有浏览器，会由系统给出可用的应用列表。 */
    public static void openDownloadPage(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable e) {
            Log.w(TAG, "无法打开下载页", e);
        }
    }

    /** 当前版本号，来自 build.gradle 的 versionName。 */
    public static String currentVersion(Context ctx) {
        return localVersion(ctx);
    }

    /** 当前版本号，来自 build.gradle 的 versionName。 */
    private static String localVersion(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable e) {
            return "0.0.0";
        }
    }

    /** 按段数值比较：1.10.0 > 1.9.0（不能字符串比）。 */
    public static int compare(String a, String b) {
        String[] x = a.split("[.\\-+]");
        String[] y = b.split("[.\\-+]");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? num(x[i]) : 0;
            int yi = i < y.length ? num(y[i]) : 0;
            if (xi != yi) {
                return xi > yi ? 1 : -1;
            }
        }
        return 0;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "HongguoTV");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 256 * 1024) {
                    return null;
                }
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }
}

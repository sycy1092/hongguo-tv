package cn.hongguo.tv.v5;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import android.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 设备注册：每台安装自己向 log.snssdk.com 领一个匿名设备身份。
 *
 * 对应桌面端 phone_account_device.prepare_registration / parse_identity / registration_cookies。
 * 不再依赖随包共享的设备身份。
 */
public final class DeviceRegistration {

    private static final String TAG = "HgV5Register";
    private static final String REGISTER_URL = "https://log.snssdk.com/service/2/device_register/";
    private static final String PREFS = "hg_v5_device";
    private static final int VERSION_CODE = 74732;
    private static final String VERSION_NAME = "7.4.7.32";
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final class Identity {
        public final String deviceId;
        public final String iid;
        public final String cdid;
        public final String token;
        Identity(String deviceId, String iid, String cdid, String token) {
            this.deviceId = deviceId;
            this.iid = iid;
            this.cdid = cdid;
            this.token = token;
        }
    }

    private DeviceRegistration() {}

    /** 读取已注册身份；没有则注册并持久化。失败返回 null。 */
    public static synchronized Identity ensure(Context context) {
        Identity saved = load(context);
        if (saved != null) return saved;
        try {
            Identity identity = register(context);
            save(context, identity);
            return identity;
        } catch (Exception error) {
            Log.w(TAG, "register failed", error);
            return null;
        }
    }

    public static Identity load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String deviceId = prefs.getString("device_id", "");
        String iid = prefs.getString("iid", "");
        String cdid = prefs.getString("cdid", "");
        if (isId(deviceId) && isId(iid) && cdid != null && !cdid.isEmpty()) {
            return new Identity(deviceId, iid, cdid, prefs.getString("token", ""));
        }
        return null;
    }

    private static boolean isId(String value) {
        return value != null && value.matches("[1-9][0-9]{4,29}");
    }

    public static Identity register(Context context) throws Exception {
        long milliseconds = System.currentTimeMillis();
        String cdid = UUID.randomUUID().toString();
        String openudid = randomHex(8);
        DisplayMetrics metrics = metrics(context);
        String resolution = metrics.widthPixels + "x" + metrics.heightPixels;

        Map<String, String> params = new TreeMap<>();
        params.put("aid", "8662");
        params.put("app_name", "novelread");
        params.put("channel", "honor_8662_64");
        params.put("version_code", String.valueOf(VERSION_CODE));
        params.put("version_name", VERSION_NAME);
        params.put("manifest_version_code", String.valueOf(VERSION_CODE));
        params.put("update_version_code", String.valueOf(VERSION_CODE));
        params.put("device_platform", "android");
        params.put("os", "android");
        params.put("ssmix", "a");
        params.put("device_type", safe(Build.MODEL, "RMO-AN00"));
        params.put("device_brand", safe(Build.BRAND, "honor").toLowerCase(java.util.Locale.ROOT));
        params.put("os_api", String.valueOf(Build.VERSION.SDK_INT));
        params.put("os_version", String.valueOf(Build.VERSION.RELEASE));
        params.put("resolution", resolution);
        params.put("dpi", String.valueOf(metrics.densityDpi));
        params.put("ac", "wifi");
        params.put("language", "zh");
        params.put("openudid", openudid);
        params.put("cdid", cdid);
        params.put("tt_data", "a");
        params.put("_rticket", String.valueOf(milliseconds));
        params.put("ts", String.valueOf(milliseconds / 1000));
        params.put("package", "com.phoenix.read");
        params.put("first_launch_timestamp", String.valueOf(milliseconds / 1000));
        params.put("last_deeplink_update_version_code", "0");
        params.put("cpu_support64", "true");
        params.put("host_abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a");
        params.put("is_guest_mode", "0");
        params.put("app_type", "normal");
        params.put("minor_status", "0");
        params.put("appTheme", "light");
        params.put("is_preinstall", "0");
        params.put("need_personal_recommend", "1");
        params.put("is_android_pad", "0");
        params.put("is_android_fold", "0");
        params.put("md", "0");
        params.put("cronet_version", "8d40f833_2026-03-03");
        params.put("ttnet_version", "4.2.243.31-douyin");
        params.put("use_store_region_cookie", "1");

        JSONObject header = new JSONObject();
        header.put("access", "wifi");
        header.put("aid", 8662);
        header.put("app_version", VERSION_NAME);
        header.put("apk_first_install_time", milliseconds);
        header.put("cdid", cdid);
        header.put("channel", params.get("channel"));
        header.put("clientudid", UUID.randomUUID().toString());
        header.put("cpu_abi", params.get("host_abi"));
        header.put("density_dpi", metrics.densityDpi);
        header.put("device_brand", params.get("device_brand"));
        header.put("device_category", "phone");
        header.put("device_manufacturer", safe(Build.MANUFACTURER, "HONOR"));
        header.put("device_model", safe(Build.MODEL, "RMO-AN00"));
        header.put("device_platform", "android");
        header.put("display_density", "xxhdpi");
        header.put("display_name", "果果短剧");
        header.put("git_hash", "fe95b95");
        header.put("guest_mode", 0);
        header.put("ipv6_list", new org.json.JSONArray());
        header.put("is_system_app", 0);
        header.put("language", "zh");
        header.put("manifest_version_code", VERSION_CODE);
        header.put("not_request_sender", 0);
        header.put("oaid_may_support", true);
        header.put("openudid", openudid);
        header.put("os", "Android");
        header.put("os_api", Build.VERSION.SDK_INT);
        header.put("os_version", Build.VERSION.RELEASE);
        header.put("package", "com.phoenix.read");
        header.put("region", "CN");
        header.put("release_build", safe(Build.DISPLAY, "unknown") + "_" + (milliseconds / 1000));
        header.put("req_id", UUID.randomUUID().toString());
        header.put("resolution", metrics.heightPixels + "x" + metrics.widthPixels);
        header.put("rom", safe(Build.VERSION.INCREMENTAL, "unknown"));
        header.put("rom_version", safe(Build.DISPLAY, "unknown"));
        header.put("sdk_flavor", "china");
        header.put("sdk_target_version", 29);
        header.put("sdk_version", "3.7.3-rc.116-douyin");
        header.put("sig_hash", "aea615ab910015038f73c47e45d21466");
        header.put("sim_serial_number", new org.json.JSONArray());
        header.put("timezone", 8);
        header.put("tz_name", "Asia/Shanghai");
        header.put("tz_offset", 28800);
        header.put("update_version_code", VERSION_CODE);
        header.put("version_code", VERSION_CODE);
        JSONObject custom = new JSONObject();
        custom.put("is_android_fold", 0);
        custom.put("filter_warn", 0);
        custom.put("is_android_pad", 0);
        custom.put("client_ipv4", "0.0.0.0");
        custom.put("web_ua", "Mozilla/5.0 (Linux; Android " + Build.VERSION.RELEASE
                + "; " + safe(Build.MODEL, "RMO-AN00") + ") AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36");
        header.put("custom", custom);

        JSONObject payload = new JSONObject();
        payload.put("magic_tag", "ss_app_log");
        payload.put("header", header);
        payload.put("_gen_time", milliseconds);
        byte[] body = TTEncrypt.encrypt(payload.toString().getBytes(StandardCharsets.UTF_8));

        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (query.length() > 0) query.append('&');
            query.append(percent(entry.getKey())).append('=').append(percent(entry.getValue()));
        }
        String url = REGISTER_URL + "?" + query;

        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        Map<String, String> cookies = new LinkedHashMap<>();
        byte[] reply;
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(25000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/octet-stream;tt-data=a");
            connection.setRequestProperty("Content-Encoding", "gzip");
            connection.setRequestProperty("Accept-Encoding", "gzip");
            connection.setRequestProperty("Accept", "application/json; charset=utf-8,application/x-protobuf");
            connection.setRequestProperty("X-SS-STUB", md5Hex(body));
            connection.setRequestProperty("X-SS-DP", "8662");
            connection.setRequestProperty("X-SS-REQ-TICKET", String.valueOf(milliseconds));
            connection.setRequestProperty("X-Khronos", String.valueOf(milliseconds / 1000));
            connection.setRequestProperty("X-Argus", Base64.encodeToString(
                    new byte[]{(byte) ((milliseconds / 1000) >>> 24), (byte) ((milliseconds / 1000) >>> 16),
                            (byte) ((milliseconds / 1000) >>> 8), (byte) (milliseconds / 1000)}, Base64.NO_WRAP));
            connection.setRequestProperty("X-TT-Request-Tag", "t=0;n=1");
            connection.setRequestProperty("Log-Encode-Type", "gzip");
            connection.setRequestProperty("Passport-SDK-Version", "60755");
            connection.setRequestProperty("Sdk-Version", "2");
            connection.setRequestProperty("X-TT-Store-Region", "cn");
            connection.setRequestProperty("X-TT-Store-Region-Src", "did");
            connection.setRequestProperty("X-VC-Bdturing-SDK-Version", "4.0.3.cn");
            connection.setRequestProperty("User-Agent", "com.phoenix.read/" + VERSION_CODE
                    + " (Linux; U; Android " + Build.VERSION.RELEASE + "; zh_CN; "
                    + safe(Build.MODEL, "RMO-AN00") + "; Cronet/TTNetVersion:8d40f833 2026-08-31)");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("register http " + code);
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                int count;
                while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
                reply = buffer.toByteArray();
            }
            for (Map.Entry<String, List<String>> field : connection.getHeaderFields().entrySet()) {
                if (field.getKey() == null || !"Set-Cookie".equalsIgnoreCase(field.getKey())) continue;
                for (String line : field.getValue()) collectCookie(line, cookies);
            }
        } finally {
            connection.disconnect();
        }
        byte[] plain;
        if (TTEncrypt.startsWithMagic(reply)) {
            plain = TTEncrypt.decrypt(reply);
        } else if (reply.length > 2 && (reply[0] & 0xFF) == 0x1F && (reply[1] & 0xFF) == 0x8B) {
            plain = gunzip(reply);
        } else {
            plain = reply;
        }
        JSONObject root = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        String deviceId = firstNonEmpty(root.optString("device_id_str"), root.optString("device_id"));
        String iid = firstNonEmpty(root.optString("install_id_str"), root.optString("install_id"));
        if (!isId(deviceId) || !isId(iid)) throw new IOException("device-not-issued");
        Identity identity = new Identity(deviceId, iid, cdid, root.optString("device_token", ""));
        Identity saved = identity;
        save(context, saved);
        saveCookies(context, cookies);
        return saved;
    }

    private static void collectCookie(String line, Map<String, String> cookies) {
        for (String part : line.split(";")) {
            int equals = part.indexOf('=');
            if (equals <= 0) continue;
            String name = part.substring(0, equals).trim();
            String value = part.substring(equals + 1).trim();
            if ("ttreq".equals(name) || "odin_tt".equals(name)
                    || "store-region".equals(name) || "store-region-src".equals(name)) {
                cookies.put(name, value);
            }
        }
    }

    private static void save(Context context, Identity identity) {
        // 内容接口复用这台注册设备：写进 DeviceIdentity 读的 hg_device（保留会话 id）。
        android.content.SharedPreferences content =
                context.getSharedPreferences("hg_device", Context.MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = content.edit()
                .putString("device_id", identity.deviceId)
                .putString("iid", identity.iid)
                .putString("cdid", identity.cdid);
        if (content.getString("normal_session_id", "").isEmpty()) {
            editor.putString("normal_session_id", java.util.UUID.randomUUID() + "#1");
        }
        if (content.getString("cold_start_session_id", "").isEmpty()) {
            editor.putString("cold_start_session_id", java.util.UUID.randomUUID().toString());
        }
        editor.apply();
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("device_id", identity.deviceId)
                .putString("iid", identity.iid)
                .putString("cdid", identity.cdid)
                .putString("token", identity.token)
                .putLong("saved_at", System.currentTimeMillis())
                .apply();
    }

    private static void saveCookies(Context context, Map<String, String> cookies) {
        if (cookies.isEmpty()) return;
        JSONObject root = new JSONObject(cookies);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("cookies", root.toString()).apply();
    }

    /** 注册时拿到的 cookies（ttreq / store-region 等），取流时带回去。 */
    public static Map<String, String> cookies(Context context) {
        Map<String, String> result = new LinkedHashMap<>();
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("cookies", "");
        if (raw == null || raw.isEmpty()) return result;
        try {
            JSONObject root = new JSONObject(raw);
            java.util.Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                result.put(key, root.optString(key));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static byte[] gunzip(byte[] data) throws Exception {
        try (java.util.zip.GZIPInputStream input = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int count;
            while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
            return buffer.toByteArray();
        }
    }

    private static String firstNonEmpty(String first, String second) {
        if (first != null && !first.isEmpty() && !"0".equals(first)) return first;
        return second;
    }

    private static DisplayMetrics metrics(Context context) {
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (manager != null && manager.getDefaultDisplay() != null) {
            manager.getDefaultDisplay().getRealMetrics(metrics);
        }
        return metrics;
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String randomHex(int bytes) {
        byte[] data = new byte[bytes];
        RANDOM.nextBytes(data);
        StringBuilder text = new StringBuilder();
        for (byte value : data) text.append(String.format("%02x", value));
        return text.toString();
    }

    private static String percent(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8");
        } catch (Exception error) {
            return value;
        }
    }

    private static String md5Hex(byte[] data) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("MD5").digest(data);
        StringBuilder text = new StringBuilder();
        for (byte value : digest) text.append(String.format("%02X", value));
        return text.toString();
    }
}
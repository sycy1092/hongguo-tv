package cn.hongguo.tv.v5;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * v5 会话：向 mssdk 换 token/ladon 并缓存。
 *
 * 对应桌面端 phone_sdk_session_v5.SessionStore.ensure 的主路径：第一次不带 token，
 * 202 表示还要带 token 再确认一次，200 表示完成。失败一律丢弃缓存、下轮重新交换。
 */
public final class V5Session {

    private static final String TAG = "HgV5Session";
    private static final String PREFS = "hg_v5_session";

    public static final class Session {
        public final String token;
        public final int ladon;
        public final int status;
        Session(String token, int ladon, int status) {
            this.token = token;
            this.ladon = ladon;
            this.status = status;
        }
    }

    private V5Session() {}

    /** 直接交换，不读缓存（探测用）。 */
    public static Session exchange(Context context, V5Codec.Materials materials,
                                   V5Codec.ImageParts image) throws Exception {
        return exchange(context, materials, image, null);
    }

    public static Session exchange(Context context, V5Codec.Materials materials,
                                   V5Codec.ImageParts image, File trace) throws Exception {
        if (!V5Digest.initialize(context)) {
            throw new IOException("digest 不可用：SDK 镜像没加载起来");
        }
        V5Sign.Core core = (payload, selector, seconds) -> V5Digest.digest(payload, selector, (int) seconds);
        Map<String, String> params = V5Bootstrap.deviceParams(context);
        long milliseconds = System.currentTimeMillis();
        V5Bootstrap.Request first = V5Bootstrap.build(context, params, materials.signingKey,
                materials.exchangeKey, image, null, 0, milliseconds, core);
        byte[] reply = post(first);
        if (trace != null) {
            append(trace, "reply1 bytes=" + reply.length + " head=" + headHex(reply, 48) + "\n");
            StringBuilder numbers = new StringBuilder("fields=");
            for (V5Codec.Field field : V5Codec.wireFields(reply)) {
                numbers.append(field.number).append('/').append(field.encoding).append(' ');
            }
            append(trace, numbers.append('\n').toString());
        }
        String[] parsed = V5Codec.exchangeResponse(reply, materials.exchangeKey, image.exchangeInnerKey);
        String token = parsed[0];
        int status = (int) Long.parseLong(parsed[1]);
        Log.i(TAG, "step1 status=" + status + " tokenLen=" + token.length());
        if (status == 202) {
            V5Bootstrap.Request second = V5Bootstrap.build(context, params, materials.signingKey,
                    materials.exchangeKey, image, token, first.nextLadon,
                    System.currentTimeMillis(), core);
            byte[] again = post(second);
            String[] finalParsed = V5Codec.exchangeResponse(again, materials.exchangeKey,
                    image.exchangeInnerKey);
            token = finalParsed[0];
            status = (int) Long.parseLong(finalParsed[1]);
            Log.i(TAG, "step2 status=" + status + " tokenLen=" + token.length());
        }
        Session session = new Session(token, status, status);
        return session;
    }

    /** 读缓存；没有就交换一次并写缓存。 */
    public static Session ensure(Context context, V5Codec.Materials materials,
                                 V5Codec.ImageParts image, File traceFile) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String token = prefs.getString("token", "");
        int ladon = prefs.getInt("ladon", 0);
        long savedAt = prefs.getLong("saved_at", 0);
        if (token != null && !token.isEmpty() && System.currentTimeMillis() - savedAt < 6 * 3600_000L) {
            return new Session(token, ladon, 200);
        }
        try {
            Session session = exchange(context, materials, image);
            prefs.edit().putString("token", session.token).putInt("ladon", session.ladon)
                    .putLong("saved_at", System.currentTimeMillis()).apply();
            append(traceFile, "session ok tokenLen=" + session.token.length() + " status=" + session.status + "\n");
            return session;
        } catch (Exception error) {
            append(traceFile, "session failed " + error.getClass().getSimpleName() + ": "
                    + String.valueOf(error.getMessage()) + "\n");
            return null;
        }
    }

    /** 丢弃缓存会话，下次 ensure 必须重新交换。 */
    public static void forget(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove("token").remove("ladon").remove("saved_at").apply();
    }

    public static byte[] post(V5Bootstrap.Request request) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(request.url).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            for (Map.Entry<String, String> header : request.headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            try (OutputStream output = connection.getOutputStream()) {
                output.write(request.body);
            }
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new IOException("http " + code);
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                int count;
                while ((count = input.read(block)) > 0) {
                    buffer.write(block, 0, count);
                    if (buffer.size() > 131072) throw new IOException("response too large");
                }
                byte[] data = buffer.toByteArray();
                if (data.length == 0) throw new IOException("empty response");
                return data;
            }
        } finally {
            connection.disconnect();
        }
    }

    static String headHex(byte[] data, int limit) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(limit, data.length); i++) text.append(String.format("%02x", data[i]));
        return text.toString();
    }

    public static void append(File file, String text) {
        if (file == null) return;
        try (FileOutputStream output = new FileOutputStream(file, true)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }
}

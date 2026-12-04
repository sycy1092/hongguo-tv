package cn.hongguo.tv.v5;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/**
 * v5 客户端：素材加载、会话缓存、取流请求与响应解析。
 *
 * Api.videoModel 在三条旧路由都拿不到模型时调这里；成功返回上游原始 video_model。
 */
public final class V5Client {

    private static volatile V5Codec.Materials materials;
    private static volatile V5Codec.ImageParts image;
    private static volatile String token;
    private static volatile int ladon;

    private V5Client() {}

    private static synchronized boolean prepare(Context context) {
        if (materials != null && image != null) return true;
        try {
            byte[] config = readAsset(context, "sdk-app-config.encoded");
            materials = V5Codec.decodeAppConfig(config, "8662");
            File library = new File(context.getApplicationInfo().nativeLibraryDir, "libhongguo_signer.so");
            image = V5Codec.readSdkImage(java.nio.file.Files.readAllBytes(library.toPath()));
            return V5Digest.initialize(context);
        } catch (Throwable error) {
            return false;
        }
    }

    /** 取一集的 video_model；失败抛 IOException。 */
    public static JSONObject videoModel(Context context, String vid, File trace) throws IOException {
        if (!prepare(context)) throw new IOException("v5 素材不可用");
        if (token == null) {
            V5Session.Session session = V5Session.ensure(context, materials, image, trace);
            if (session == null) throw new IOException("v5 会话建立失败");
            seedSession(session.token, session.ladon);
        }
        Map<String, String> params = V5Bootstrap.deviceParams(context);
        V5Sign.Core core = (payload, selector, seconds) -> V5Digest.digest(payload, selector, (int) seconds);
        long milliseconds = System.currentTimeMillis();
        try {
            V5Bootstrap.Request request = V5Playback.build(params, vid, token, ladon, milliseconds,
                    materials.signingKey, materials.exchangeKey, image, core);
            if (trace != null) {
                V5Session.append(trace, "v5 req url=" + request.url + "\\n");
                V5Session.append(trace, "v5 req bodyMd5=" + V5Bootstrap.hex(V5Cipher.md5(request.body))
                        + " len=" + request.body.length + "\\n");
            }
            byte[] reply = V5Session.post(request);
            if (trace != null) {
                V5Session.append(trace, "v5 playback vid=" + vid + " bytes=" + reply.length + "\n");
            }
            ladon = request.nextLadon;
            JSONObject root = new JSONObject(new String(reply, "UTF-8"));
            JSONObject data = root.optJSONObject("data");
            JSONObject item = data == null ? null : data.optJSONObject(vid);
            JSONObject model = item == null ? null : item.optJSONObject("video_model");
            if (model != null) return model;
            if (root.optInt("code", -1) != 0) {
                throw new IOException("v5 code=" + root.optInt("code", -1));
            }
            throw new IOException("v5 没有 video_model");
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException("v5 请求失败：" + error.getClass().getSimpleName());
        }
    }

    public static void seedSession(String value, int nextLadon) {
        token = value;
        ladon = nextLadon;
    }

    private static byte[] readAsset(Context context, String name) throws IOException {
        try (java.io.InputStream input = context.getAssets().open(name)) {
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int count;
            while ((count = input.read(block)) > 0) buffer.write(block, 0, count);
            return buffer.toByteArray();
        }
    }
}
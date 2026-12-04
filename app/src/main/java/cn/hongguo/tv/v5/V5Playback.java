package cn.hongguo.tv.v5;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Deflater;

/**
 * v5 取流请求：`/novel/player/multi_video_model/player/v1`。
 *
 * 对应桌面端 phone_playback_request_v5.prepare_playback_v5：
 * query 与 bootstrap 不同（没有 sdk_ver 等），body 是 gzip 的 JSON，
 * 上下文前缀是 0x0504，最终由 V5Bootstrap.sign 统一签名。
 */
public final class V5Playback {

    public static final String HOST = "api5-normal-sinfonlineb.fqnovel.com";
    public static final String PATH = "/novel/player/multi_video_model/player/v1";

    private V5Playback() {}

    public static V5Bootstrap.Request build(Map<String, String> params, String vid, String token,
                                            int previousLadon, long milliseconds,
                                            byte[] signingKey, byte[] exchangeKey,
                                            V5Codec.ImageParts image, V5Sign.Core core) throws Exception {
        Map<String, String> merged = new LinkedHashMap<>(params);
        merged.put("version_code", "74332");
        merged.put("version_name", "7.4.3.32");
        merged.put("update_version_code", "74332");
        merged.put("manifest_version_code", "74332");
        merged.put("device_platform", "android");
        merged.put("os", "android");
        merged.put("_rticket", String.valueOf(milliseconds));
        merged.put("need_personal_recommend", "1");
        merged.remove("rom_version");
        merged.put("device_brand", lower(merged.get("device_brand")));

        String[] names = ("device_platform os ssmix _rticket cdid channel aid app_name version_code " +
                "version_name manifest_version_code update_version_code resolution dpi device_type " +
                "device_brand language os_api os_version ac host_abi dragon_device_type pv_player " +
                "compliance_status need_personal_recommend player_so_load is_android_pad_screen " +
                "device_id iid klink_egdi").split(" ");
        StringBuilder query = new StringBuilder();
        for (String name : names) {
            String value = merged.get(name);
            if (value == null || value.isEmpty()) continue;
            if (query.length() > 0) query.append('&');
            query.append(V5Bootstrap.percent(name)).append('=').append(V5Bootstrap.percent(value));
        }

        String json = "{\"dr_scene\":\"player\",\"mixed_video_id_map\":{\"1004\":[\"" + vid + "\"]},"
                + "\"biz_param\":{\"detail_page_version\":0,\"device_level\":4,\"disable_digg_stat\":false,"
                + "\"need_all_video_definition\":true,\"need_mp4_align\":false,\"use_os_player\":false,"
                + "\"use_server_dns\":false,\"video_platform\":1024}}";
        byte[] body = gzip(json.getBytes(StandardCharsets.UTF_8));
        byte[] prefix = new byte[]{4, 5, 0, 0, 0, 0, 0, 0};
        V5Bootstrap.Request request = V5Bootstrap.sign("https://" + HOST, PATH, merged,
                query.toString().getBytes(StandardCharsets.US_ASCII), body, prefix, token,
                previousLadon, milliseconds, signingKey, image, core);
        Map<String, String> headers = new LinkedHashMap<>(request.headers);
        headers.put("Content-Type", "application/json; charset=utf-8");
        headers.put("Content-Encoding", "gzip");
        headers.put("Accept", "application/json");
        headers.put("X-Reading-Request", milliseconds + "-" + (100000000 + V5Bootstrap.randomInt(900000000)));
        headers.put("X-TT-Store-Region", "cn-ln");
        headers.put("X-TT-Store-Region-Src", "did");
        headers.put("Cookie", "install_id=" + params.get("iid") + "; store-region=cn-ln; store-region-src=did");
        headers.put("X-SS-REQ-TICKET", String.valueOf(milliseconds));
        return new V5Bootstrap.Request(request.url, headers, body, request.nextLadon);
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(java.util.Locale.ROOT);
    }

    /** Python gzip.compress(…, mtime=0) 的等价物：固定头的 gzip 帧。 */
    static byte[] gzip(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x1F);
        out.write(0x8B);
        out.write(0x08);
        out.write(0x00);
        for (int i = 0; i < 4; i++) out.write(0x00);
        out.write(0x00);
        out.write(0xFF);
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            deflater.setInput(data);
            deflater.finish();
            byte[] buffer = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                out.write(buffer, 0, count);
            }
        } finally {
            deflater.end();
        }
        long crc = crc32(data);
        for (int i = 0; i < 4; i++) out.write((int) ((crc >>> (8 * i)) & 0xFF));
        for (int i = 0; i < 4; i++) out.write((int) ((data.length >>> (8 * i)) & 0xFF));
        return out.toByteArray();
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data, 0, data.length);
        return crc.getValue();
    }
}

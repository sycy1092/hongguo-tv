package cn.hongguo.phone.ui;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 统一的取轨逻辑：先按模型挑可解码轨道，挑不到再按 PC 客户端的方式重取兼容轨道。
 *
 * 播放和预缓存都走这里，保证两边选中的是同一档清晰度（缓存键就是清晰度），
 * 不会出现「播放要 1080p、缓存里是 720p」这种各下一份的情况。
 */
final class PhoneTracks {

    /** 默认上限：1080p。用户选了更低画质就按选择的档位取。 */
    static final int DEFAULT_CAP = 1080;

    private PhoneTracks() {}

    static final class Unavailable extends IOException {
        Unavailable() {
            super("这集没有手机能解码的清晰度");
        }
    }

    /** 按清晰度上限取一档可解码轨道（竖版片源按短边算清晰度）。 */
    static TrackPicker.Track pick(Api api, String vid, int cap) throws IOException {
        // 22-24 点上游常返回「200 空包」：退避重试几次再判失败，别让自动连播直接卡住。
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return pickOnce(api, vid, cap);
            } catch (Unavailable unavailable) {
                throw unavailable;
            } catch (IOException error) {
                last = error;
                cn.hongguo.tv.util.DiagLog.log("pick-retry", "attempt=" + attempt + " vid=" + vid + " err=" + error.getMessage());
                if (attempt < 2) {
                    try { Thread.sleep(800L * (attempt + 1)); } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                        throw error;
                    }
                }
            }
        }
        throw last == null ? new IOException("取流失败") : last;
    }

    private static TrackPicker.Track pickOnce(Api api, String vid, int cap) throws IOException {
        List<TrackPicker.Track> tracks = list(api, vid);
        for (TrackPicker.Track track : tracks) {
            if (shortSide(track) <= cap && track.decodable()) return track;
        }
        // 没有低于上限的档位时退回最高可解码档（和 TV 端一致，别直接失败）。
        for (TrackPicker.Track track : tracks) {
            if (track.decodable()) return track;
        }
        // 编码名不在白名单里（比如新版 bytevc2）但确实有地址：交给系统解码器试一次。
        for (TrackPicker.Track track : tracks) {
            if (hasUrl(track)) return track;
        }
        throw new Unavailable();
    }


    private static boolean hasUrl(TrackPicker.Track track) {
        return (track.mainUrl != null && !track.mainUrl.isEmpty())
                || (track.backupUrl != null && !track.backupUrl.isEmpty())
                || (track.urls != null && !track.urls.isEmpty());
    }

    /** 「多少 P」看短边：1080×1920 的竖版就是 1080P，1920×1080 的横版也一样。 */
    static int shortSide(TrackPicker.Track track) {
        return Math.min(track.width, track.height);
    }

    /**
     * 这一集所有可解码的轨道，按分辨率从高到低、同名清晰度去重。
     *
     * 模型里只有 PC 解不了的轨道时，会再按 PC 客户端方式重取一次兼容轨道。
     */
    static List<TrackPicker.Track> list(Api api, String vid) throws IOException {
        JSONObject model = api.videoModel(vid);
        JSONObject videoModel = Api.findVideoModel(model, vid);
        if (videoModel == null) throw new IOException("这集暂时没有播放地址");
        List<TrackPicker.Track> tracks = collect(videoModel);
        if (tracks.isEmpty()) {
            JSONObject compatible = api.compatibleVideoModel(videoModel, vid);
            JSONObject compatibleModel = compatible == null ? null : Api.findVideoModel(compatible, vid);
            if (compatibleModel == null) compatibleModel = compatible;
            if (compatibleModel != null) tracks = collect(compatibleModel);
        }
        return tracks;
    }

    private static List<TrackPicker.Track> collect(JSONObject model) {
        Map<String, TrackPicker.Track> byDefinition = new LinkedHashMap<>();
        for (int cap : new int[]{1080, 720, 540, 480, 360, 0}) {
            try {
                TrackPicker.Track track = TrackPicker.pick(model, cap);
                if (track != null && track.decodable()) byDefinition.put(track.definition, track);
            } catch (Exception ignored) {
                // 这一档挑不到就继续试更低的。
            }
        }
        List<TrackPicker.Track> tracks = new ArrayList<>(byDefinition.values());
        Collections.sort(tracks, (left, right) -> Integer.compare(shortSide(right), shortSide(left)));
        return tracks;
    }
}
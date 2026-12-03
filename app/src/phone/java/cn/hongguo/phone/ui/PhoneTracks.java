package cn.hongguo.phone.ui;

import org.json.JSONObject;

import java.io.IOException;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 统一的取轨逻辑：先按模型挑可解码轨道，挑不到再按 PC 客户端的方式重取兼容轨道。
 *
 * 播放和预缓存都走这里，保证两边选中的是同一档清晰度（缓存键就是清晰度），
 * 不会出现「播放要 1080p、缓存里是 720p」这种各下一份的情况。
 */
final class PhoneTracks {

    private PhoneTracks() {}

    static final class Unavailable extends IOException {
        Unavailable() {
            super("这集没有手机能解码的清晰度");
        }
    }

    static TrackPicker.Track pick(Api api, String vid) throws IOException {
        JSONObject model = api.videoModel(vid);
        JSONObject videoModel = Api.findVideoModel(model, vid);
        if (videoModel == null) throw new IOException("这集暂时没有播放地址");
        TrackPicker.Track track = tryPick(videoModel);
        if (track != null) return track;
        // 模型里只有 ByteVC2 之类本机解不了的轨道时，按 PC 客户端方式重取兼容轨道。
        JSONObject compatible = api.compatibleVideoModel(videoModel, vid);
        JSONObject compatibleModel = compatible == null ? null : Api.findVideoModel(compatible, vid);
        if (compatibleModel == null) compatibleModel = compatible;
        if (compatibleModel != null) {
            track = tryPick(compatibleModel);
            if (track != null) return track;
        }
        throw new Unavailable();
    }

    private static TrackPicker.Track tryPick(JSONObject model) {
        try {
            return TrackPicker.pick(model, 1080);
        } catch (Exception unable) {
            return null;
        }
    }
}

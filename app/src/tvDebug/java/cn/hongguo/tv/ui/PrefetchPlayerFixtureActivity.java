package cn.hongguo.tv.ui;

import android.os.Bundle;
import java.io.IOException;
import java.lang.reflect.Field;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.net.Http;
import cn.hongguo.tv.media.TrackPicker;

/** Debug-only local media transport; the production preparation/player code is unchanged. */
public final class PrefetchPlayerFixtureActivity extends PlayerActivity {
    @Override protected void onCreate(Bundle saved) {
        if (!getPackageName().endsWith(".qa") || Account.load(this).loggedIn()) throw new IllegalStateException("Empty QA account required");
        super.onCreate(saved);
        try {
            Api offline = new Api(this);
            Field signer = Api.class.getDeclaredField("signerAdapter"); signer.setAccessible(true);
            signer.set(offline, (Http.Signer) (url, headers, body) -> { throw new IOException("Local media fixture"); });
            Field field = PlayerActivity.class.getDeclaredField("api"); field.setAccessible(true); field.set(this, offline);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    @Override protected TrackPicker.Track episodeTrack(String vid, int cap) throws Exception {
        String origin = getIntent().getStringExtra("fixture_origin");
        if (origin == null || !origin.matches("http://127\\.0\\.0\\.1:[0-9]+") || !vid.matches("qa-prefetch-[0-9]+-[0-9]+"))
            throw new IOException("Invalid local media fixture");
        return TrackPicker.direct(origin + "/" + vid + "/" + cap + ".mp4", cap + "p");
    }
}

package cn.hongguo.tv.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;


/** 预约列表解析：只读，待上线/已上线两个分区。 */
public class ReservationsTest {

    private static JSONObject root(String items) throws Exception {
        return new JSONObject("{\"code\":0,\"data\":{\"subscribe_items\":" + items + ",\"has_more\":false}}");
    }

    private static JSONObject row(String seriesId, String itemId, boolean online, boolean subscribed,
                                  String title, int episodes, long publishAt, String note) throws Exception {
        JSONObject video = new JSONObject();
        video.put("series_title", title);
        video.put("series_cover", "https://example.invalid/" + seriesId + ".jpg");
        video.put("episode_cnt", episodes);
        JSONObject detail = new JSONObject();
        detail.put("video_detail", video);
        detail.put("series_id", seriesId);
        JSONObject row = new JSONObject();
        row.put("item_id", itemId);
        row.put("series_id", seriesId);
        row.put("is_online", online);
        row.put("has_subscribed", subscribed);
        row.put("subscribe_data", detail);
        row.put("schedule_publish_time", publishAt);
        row.put("sub_info", note);
        return row;
    }

    @Test public void parsesOfflineAndOnlinePartitions() throws Exception {
        JSONObject payload = root("[" + row("7700000000000000001", "8800000000000000001", false, true,
                "待上线短剧", 60, 1795500000L, "预计11月23日上线") + "," +
                row("7700000000000000002", "8800000000000000002", true, true,
                        "已上线短剧", 78, 0, "") + "]");
        List<Reservations.Item> items = Reservations.parse(payload, false);
        assertEquals(2, items.size());
        Reservations.Item first = items.get(0);
        assertEquals("7700000000000000001", first.id);
        assertEquals("待上线短剧", first.title);
        assertEquals(60, first.episodeCount);
        assertEquals("预计11月23日上线", first.note);
        assertEquals(1795500000000L, first.publishAt); // 秒 -> 毫秒
        assertFalse(first.online);
        assertTrue(items.get(1).online);
    }

    @Test public void skipsRowsThatAreNotActuallySubscribed() throws Exception {
        JSONObject payload = root("[" + row("7700000000000000003", "8800000000000000003", false, false,
                "没预约的", 10, 0, "") + "]");
        assertTrue(Reservations.parse(payload, false).isEmpty());
    }

    @Test public void keepsOnlineFlagFromThePartitionRequest() throws Exception {
        JSONObject payload = root("[" + row("7700000000000000004", "8800000000000000004", true, true,
                "已上线", 20, 0, "") + "]");
        List<Reservations.Item> items = Reservations.parse(payload, true);
        assertEquals(1, items.size());
        assertTrue(items.get(0).online);
    }

    @Test public void rejectsAnUnreadableEnvelope() throws Exception {
        try {
            Reservations.parse(new JSONObject("{\"code\":1001}"), false);
            fail("should reject");
        } catch (Exception expected) {
            // ok
        }
    }

    @Test public void usesReservationIdWhenSeriesIdIsMissing() throws Exception {
        JSONObject detail = new JSONObject();
        JSONObject video = new JSONObject();
        video.put("series_title", "只有预约 id");
        video.put("episode_cnt", 5);
        detail.put("video_detail", video);
        JSONObject row = new JSONObject();
        row.put("item_id", "8800000000000000005");
        row.put("has_subscribed", true);
        row.put("is_online", false);
        row.put("subscribe_data", detail);
        List<Reservations.Item> items = Reservations.parse(root("[" + row + "]"), false);
        assertEquals(1, items.size());
        assertEquals("8800000000000000005", items.get(0).id);
        assertEquals("只有预约 id", items.get(0).title);
    }
}

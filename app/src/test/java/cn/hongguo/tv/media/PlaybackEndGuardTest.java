package cn.hongguo.tv.media;

import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackEndGuardTest {
    @Test public void ordinaryCompletionUsesDecoderPosition() {
        assertTrue(new PlaybackEndGuard().nearEnd(12000, 12000, 20000, false));
    }
    @Test public void resetPositionAtNaturalEndUsesRecentRunningSample() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11013, 12000, 11000, 1, true);
        guard.sample(100, 12000, 11900, 1, false);
        assertTrue(guard.nearEnd(100, 12000, 11905, false));
    }
    @Test public void earlyOrStillPlayingCallbackCannotUseEstimate() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(5000, 12000, 5000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 6000, false));
        guard.sample(11000, 12000, 11000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 12000, true));
    }
    @Test public void staleOrDifferentMediaSampleCannotComplete() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11000, 12000, 11000, 1, true);
        assertFalse(guard.nearEnd(100, 12000, 14000, false));
        assertFalse(guard.nearEnd(100, 13000, 12000, false));
        assertFalse(guard.nearEnd(100, 0, 12000, false));
    }
    @Test public void seekOrReplayResetRevokesPreviousSample() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(11000, 12000, 11000, 1, true);
        guard.reset();
        assertFalse(guard.nearEnd(100, 12000, 12000, false));
    }
    @Test public void doubleSpeedUsesMediaTime() {
        PlaybackEndGuard guard = new PlaybackEndGuard();
        guard.sample(10000, 12000, 5000, 2, true);
        assertTrue(guard.nearEnd(100, 12000, 6000, false));
    }
}

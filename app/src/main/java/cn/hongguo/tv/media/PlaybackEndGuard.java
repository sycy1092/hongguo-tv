package cn.hongguo.tv.media;

/** Validates an actual completion callback even when a decoder resets its EOS position. */
public final class PlaybackEndGuard {
    private int position, duration;
    private long sampledAt = -1;
    private float speed;

    public void reset() { sampledAt = -1; }

    public void sample(int position, int duration, long now, float speed, boolean playing) {
        // Keep the last running sample if a UI tick runs just before the EOS callback.
        if (!playing || duration <= 0) return;
        this.position = position;
        this.duration = duration;
        this.sampledAt = now;
        this.speed = speed;
    }

    public boolean nearEnd(int current, int duration, long now, boolean playing) {
        if (duration <= 0) return false;
        if (current >= Math.max(0, duration - 750)) return true;
        long age = now - sampledAt;
        return !playing && sampledAt >= 0 && age >= 0 && age <= 1500
                && this.duration == duration && current < position
                && position + age * (double) speed >= duration - 750;
    }
}

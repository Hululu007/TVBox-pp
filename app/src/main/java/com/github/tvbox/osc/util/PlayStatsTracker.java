package com.github.tvbox.osc.util;

/**
 * Keeps track of one playback attempt (one call to play()) so the same attempt
 * is not counted twice on the same outcome. Success is recorded when the
 * player reaches STATE_PLAYING (source opened and media recognized); failure
 * is recorded on player error or any parse / fetch error before/after it.
 */
public class PlayStatsTracker {
    private String sourceKey = "";
    private String flag = "";
    private boolean successRecorded = false;
    private boolean failureRecorded = false;

    public void begin(String sourceKey, String flag) {
        this.sourceKey = sourceKey == null ? "" : sourceKey;
        this.flag = flag == null ? "" : flag;
        successRecorded = false;
        failureRecorded = false;
    }

    public void onPlaying() {
        if (successRecorded || sourceKey.isEmpty()) return;
        successRecorded = true;
        PlayStatsManager.recordSuccess(sourceKey, flag);
    }

    public void onError(String reason) {
        if (failureRecorded || sourceKey.isEmpty()) return;
        failureRecorded = true;
        PlayStatsManager.recordFailure(sourceKey, flag);
    }
}

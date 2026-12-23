package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.bean.SourceBean;
import com.orhanobut.hawk.Hawk;

import org.json.JSONObject;

import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-line playback success / failure counters, persisted in Hawk.
 *
 * Granularities:
 *   site  : key "src:<sourceKey>"              (real playback outcome)
 *   line  : key "line:<sourceKey>|<playFlag>"  (the actual play line inside a site)
 *   probe : key "prb:<sourceKey>"              (pre-flight probe outcome, half weight)
 *
 * Ranking uses a smoothed success rate (Laplace style) so a single lucky
 * success does not permanently outrank a well-tested site:
 *   rate = (success + weight * probeOk + 1) / (success + failure + weight * (probeOk + probeFail) + 2)
 * Untested keys get 0.5 (neutral), so they keep their original order.
 *
 * Search results are NOT re-sorted by this score; instead the next search
 * submits sources in score order (see {@link #sortSources(List)}) so good
 * sources start first and finish earlier.
 */
public class PlayStatsManager {
    private static final String TAG = "VoiceBridge";
    private static final String STORE_KEY = "play_stats_v1";
    private static final double PRIOR = 1.0;
    private static final double PROBE_WEIGHT = 0.5;
    private static final long PERSIST_DEBOUNCE_MS = 2000L;
    private static final long DECAY_PERIOD_MS = 14L * 24 * 60 * 60 * 1000L;

    private static final Map<String, long[]> STATS = new ConcurrentHashMap<>();
    private static final Map<String, Long> UPDATED = new ConcurrentHashMap<>();
    private static volatile boolean loaded = false;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable PERSIST_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            persist();
        }
    };

    private PlayStatsManager() {
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            String raw = Hawk.get(STORE_KEY, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONObject root = new JSONObject(raw);
                long now = System.currentTimeMillis();
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o == null) continue;
                    long s = Math.max(0, o.optLong("s", 0));
                    long f = Math.max(0, o.optLong("f", 0));
                    long t = o.optLong("t", 0);
                    // Slowly forget old evidence so a source that used to be bad
                    // can climb back after it recovers.
                    if (t > 0 && now > t) {
                        long age = now - t;
                        if (age > DECAY_PERIOD_MS) {
                            double scale = Math.pow(0.5, (double) age / (double) DECAY_PERIOD_MS);
                            if (scale < 0.05) scale = 0.05;
                            if (s + f > 0) {
                                s = Math.round(s * scale);
                                f = Math.round(f * scale);
                                if (s + f == 0) {
                                    if (s >= f) s = 1;
                                    else f = 1;
                                }
                            }
                        }
                    }
                    if (s + f > 0) {
                        STATS.put(k, new long[]{s, f});
                        if (t > 0) UPDATED.put(k, t);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "play stats load fail: " + t);
        }
    }

    public static void recordSuccess(String sourceKey, String flag) {
        record(sourceKey, flag, true);
    }

    public static void recordFailure(String sourceKey, String flag) {
        record(sourceKey, flag, false);
    }

    private static void record(String sourceKey, String flag, boolean success) {
        if (TextUtils.isEmpty(sourceKey)) return;
        try {
            ensureLoaded();
            bump("src:" + sourceKey, success);
            if (!TextUtils.isEmpty(flag)) {
                bump("line:" + sourceKey + "|" + flag, success);
            }
            persist();
            Log.i(TAG, "play stats " + (success ? "OK" : "FAIL") + " src=" + sourceKey + " flag=" + flag
                    + " siteRate=" + String.format(java.util.Locale.US, "%.3f", siteRate(sourceKey)));
        } catch (Throwable t) {
            Log.w(TAG, "play stats record fail: " + t);
        }
    }

    /**
     * Record a definitive pre-flight probe result (OK / FAIL only, never
     * UNKNOWN). Weighted at half of a real playback and persisted lazily.
     */
    public static void recordProbe(String sourceKey, boolean success) {
        if (TextUtils.isEmpty(sourceKey)) return;
        try {
            ensureLoaded();
            bump("prb:" + sourceKey, success);
            schedulePersist();
        } catch (Throwable t) {
            Log.w(TAG, "probe stats record fail: " + t);
        }
    }

    private static void bump(String key, boolean success) {
        long[] v = STATS.get(key);
        if (v == null) {
            v = new long[]{0, 0};
            long[] old = STATS.putIfAbsent(key, v);
            if (old != null) v = old;
        }
        synchronized (v) {
            if (success) v[0]++;
            else v[1]++;
        }
        UPDATED.put(key, System.currentTimeMillis());
    }

    private static void schedulePersist() {
        MAIN.removeCallbacks(PERSIST_RUNNABLE);
        MAIN.postDelayed(PERSIST_RUNNABLE, PERSIST_DEBOUNCE_MS);
    }

    private static synchronized void persist() {
        try {
            JSONObject root = new JSONObject();
            long now = System.currentTimeMillis();
            for (Map.Entry<String, long[]> e : STATS.entrySet()) {
                long[] v = e.getValue();
                JSONObject o = new JSONObject();
                synchronized (v) {
                    if (v[0] + v[1] <= 0) continue;
                    o.put("s", v[0]);
                    o.put("f", v[1]);
                }
                Long updated = UPDATED.get(e.getKey());
                o.put("t", updated == null ? now : updated);
                root.put(e.getKey(), o);
            }
            Hawk.put(STORE_KEY, root.toString());
        } catch (Throwable t) {
            Log.w(TAG, "play stats persist fail: " + t);
        }
    }

    /** Combined site score: real playback outcome + half-weighted probe outcome. */
    public static double siteRate(String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return 0.5;
        ensureLoaded();
        return combinedSiteRate(STATS.get("src:" + sourceKey), STATS.get("prb:" + sourceKey));
    }

    private static double combinedSiteRate(long[] play, long[] probe) {
        double s = 0, f = 0, ps = 0, pf = 0;
        if (play != null) {
            synchronized (play) {
                s = play[0];
                f = play[1];
            }
        }
        if (probe != null) {
            synchronized (probe) {
                ps = probe[0];
                pf = probe[1];
            }
        }
        double total = s + f + PROBE_WEIGHT * (ps + pf);
        if (total <= 0) return 0.5;
        return (s + PROBE_WEIGHT * ps + PRIOR) / (total + 2.0 * PRIOR);
    }

    private static double siteEvidence(String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return 0;
        ensureLoaded();
        double total = 0;
        long[] play = STATS.get("src:" + sourceKey);
        if (play != null) {
            synchronized (play) {
                total += play[0] + play[1];
            }
        }
        long[] probe = STATS.get("prb:" + sourceKey);
        if (probe != null) {
            synchronized (probe) {
                total += PROBE_WEIGHT * (probe[0] + probe[1]);
            }
        }
        return total;
    }

    public static double lineRate(String sourceKey, String flag) {
        if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(flag)) return 0.5;
        ensureLoaded();
        return rate(STATS.get("line:" + sourceKey + "|" + flag));
    }

    public static long[] siteCounts(String sourceKey) {
        ensureLoaded();
        long[] v = STATS.get("src:" + (sourceKey == null ? "" : sourceKey));
        if (v == null) return new long[]{0, 0};
        synchronized (v) {
            return new long[]{v[0], v[1]};
        }
    }

    public static long[] lineCounts(String sourceKey, String flag) {
        ensureLoaded();
        long[] v = STATS.get("line:" + (sourceKey == null ? "" : sourceKey) + "|" + (flag == null ? "" : flag));
        if (v == null) return new long[]{0, 0};
        synchronized (v) {
            return new long[]{v[0], v[1]};
        }
    }

    private static double rate(long[] v) {
        if (v == null) return 0.5;
        long s, f;
        synchronized (v) {
            s = v[0];
            f = v[1];
        }
        if (s + f <= 0) return 0.5;
        return (s + PRIOR) / (s + f + 2.0 * PRIOR);
    }

    /**
     * Order sources for the next search: best score first, then most evidence,
     * ties keep the original config order (Collections.sort is stable).
     * Untested sources all score 0.5, so a fresh install keeps its old order.
     */
    public static void sortSources(List<SourceBean> list) {
        if (list == null || list.size() < 2) return;
        ensureLoaded();
        try {
            Collections.sort(list, new Comparator<SourceBean>() {
                @Override
                public int compare(SourceBean a, SourceBean b) {
                    String sa = a == null ? null : a.getKey();
                    String sb = b == null ? null : b.getKey();
                    double ra = TextUtils.isEmpty(sa) ? 0.5 : siteRate(sa);
                    double rb = TextUtils.isEmpty(sb) ? 0.5 : siteRate(sb);
                    int c = Double.compare(rb, ra);
                    if (c != 0) return c;
                    double ea = TextUtils.isEmpty(sa) ? 0 : siteEvidence(sa);
                    double eb = TextUtils.isEmpty(sb) ? 0 : siteEvidence(sb);
                    return Double.compare(eb, ea);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "sortSources fail: " + t);
        }
    }
}

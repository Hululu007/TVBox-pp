package com.github.tvbox.osc.util;

import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.bean.Movie;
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
 * Two granularities are recorded:
 *   site  : key "src:<sourceKey>"              (used to rank search candidates)
 *   line  : key "line:<sourceKey>|<playFlag>"  (the actual play line inside a site)
 *
 * Ranking uses a smoothed success rate (add-one / Laplace style) so a single
 * lucky success does not permanently outrank a well-tested site:
 *   rate = (success + 1) / (success + failure + 2)
 * Untested keys get 0.5 (neutral), so they keep their original order.
 */
public class PlayStatsManager {
    private static final String TAG = "VoiceBridge";
    private static final String STORE_KEY = "play_stats_v1";
    private static final double PRIOR = 1.0;

    private static final Map<String, long[]> STATS = new ConcurrentHashMap<>();
    private static volatile boolean loaded = false;

    private PlayStatsManager() {
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            String raw = Hawk.get(STORE_KEY, "");
            if (!TextUtils.isEmpty(raw)) {
                JSONObject root = new JSONObject(raw);
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o != null) {
                        STATS.put(k, new long[]{Math.max(0, o.optLong("s", 0)), Math.max(0, o.optLong("f", 0))});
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
    }

    private static synchronized void persist() {
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, long[]> e : STATS.entrySet()) {
                long[] v = e.getValue();
                JSONObject o = new JSONObject();
                synchronized (v) {
                    o.put("s", v[0]);
                    o.put("f", v[1]);
                }
                root.put(e.getKey(), o);
            }
            Hawk.put(STORE_KEY, root.toString());
        } catch (Throwable t) {
            Log.w(TAG, "play stats persist fail: " + t);
        }
    }

    public static double siteRate(String sourceKey) {
        if (TextUtils.isEmpty(sourceKey)) return 0.5;
        ensureLoaded();
        return rate(STATS.get("src:" + sourceKey));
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

    private static long total(long[] v) {
        if (v == null) return 0;
        synchronized (v) {
            return v[0] + v[1];
        }
    }

    /** Rank candidates by site success rate (high -> low); ties keep original order. */
    public static void sortVideos(List<Movie.Video> list) {
        if (list == null || list.size() < 2) return;
        ensureLoaded();
        try {
            Collections.sort(list, new Comparator<Movie.Video>() {
                @Override
                public int compare(Movie.Video a, Movie.Video b) {
                    String sa = a == null ? null : a.sourceKey;
                    String sb = b == null ? null : b.sourceKey;
                    double ra = TextUtils.isEmpty(sa) ? 0.5 : rate(STATS.get("src:" + sa));
                    double rb = TextUtils.isEmpty(sb) ? 0.5 : rate(STATS.get("src:" + sb));
                    int c = Double.compare(rb, ra);
                    if (c != 0) return c;
                    long ta = TextUtils.isEmpty(sa) ? 0 : total(STATS.get("src:" + sa));
                    long tb = TextUtils.isEmpty(sb) ? 0 : total(STATS.get("src:" + sb));
                    c = Long.compare(tb, ta);
                    return c;
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "sortVideos fail: " + t);
        }
    }
}

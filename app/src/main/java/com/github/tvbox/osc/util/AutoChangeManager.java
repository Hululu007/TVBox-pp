package com.github.tvbox.osc.util;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.orhanobut.hawk.Hawk;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Auto fallback manager for playback failures (影视仓 AutoChangeParseManager
 * equivalent) plus a small parsed-URL cache.
 *
 * Fallback order on a playback / parse failure:
 *   1. switch parser (ApiConfig.parseBeanList)
 *   2. switch line  (VodInfo.seriesMap keys)
 *   3. switch site  (next candidate from the latest aggregated search)
 *
 * Every attempted parser / line / site is remembered for the current title so
 * one playback session can never loop forever.
 */
public class AutoChangeManager {
    private static final String TAG = "XiriBridge";
    private static final String CACHE_PREFIX = "play_url_cache_v2_";
    private static final long CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final AutoChangeManager INSTANCE = new AutoChangeManager();

    public static AutoChangeManager get() {
        return INSTANCE;
    }

    public static class CacheEntry {
        public String url;
        public HashMap<String, String> headers;
        public long time;
    }

    private String titleKey = "";
    private final Set<String> triedParses = new HashSet<>();
    private final Set<String> triedFlags = new HashSet<>();
    private final Set<String> triedSites = new HashSet<>();

    private AutoChangeManager() {
    }

    public boolean isEnabled() {
        try {
            return Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public boolean isCacheEnabled() {
        try {
            return Hawk.get(HawkConfig.PLAY_URL_CACHE, true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Reset attempt history when a different title/source/id is opened. */
    public void beginTitle(String sourceKey, String id, String name) {
        String key = (sourceKey == null ? "" : sourceKey) + "|" + (id == null ? "" : id)
                + "|" + (name == null ? "" : name);
        if (!key.equals(titleKey)) {
            titleKey = key;
            triedParses.clear();
            triedFlags.clear();
            triedSites.clear();
        }
    }

    /** Reset attempt history (e.g. the user manually picked another line). */
    public void resetAttempts() {
        triedParses.clear();
        triedFlags.clear();
        triedSites.clear();
    }

    public void resetForManualChoice() {
        triedParses.clear();
        triedFlags.clear();
        triedSites.clear();
    }

    /** A new line may work with a parser that already failed on the old line. */
    public void resetParseAttempts() {
        triedParses.clear();
    }

    public String sessionKey(String sourceKey, String id, String playFlag, int episode) {
        return (sourceKey == null ? "" : sourceKey) + "|" + (id == null ? "" : id) + "|"
                + (playFlag == null ? "" : playFlag) + "|" + episode;
    }

    // ------------------------------------------------------------------ URL cache

    private String cacheKey(String sessionKey) {
        return CACHE_PREFIX + MD5.string2MD5(sessionKey == null ? "" : sessionKey);
    }

    public CacheEntry getCached(String sessionKey) {
        if (!isCacheEnabled() || TextUtils.isEmpty(sessionKey)) {
            return null;
        }
        try {
            String raw = Hawk.get(cacheKey(sessionKey), "");
            if (TextUtils.isEmpty(raw)) {
                return null;
            }
            JSONObject o = new JSONObject(raw);
            long time = o.optLong("t", 0L);
            if (time <= 0L || System.currentTimeMillis() - time > CACHE_TTL_MS) {
                Hawk.delete(cacheKey(sessionKey));
                return null;
            }
            String url = o.optString("u", "");
            if (TextUtils.isEmpty(url)) {
                return null;
            }
            CacheEntry e = new CacheEntry();
            e.url = url;
            e.time = time;
            e.headers = new HashMap<>();
            JSONObject h = o.optJSONObject("h");
            if (h != null) {
                Iterator<String> it = h.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    e.headers.put(k, h.optString(k, ""));
                }
            }
            return e;
        } catch (Throwable t) {
            Log.w(TAG, "cache read fail: " + t);
            return null;
        }
    }

    public void putCached(String sessionKey, String url, Map<String, String> headers) {
        if (!isCacheEnabled() || TextUtils.isEmpty(sessionKey) || TextUtils.isEmpty(url)) {
            return;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return;
        }
        if (url.contains("127.0.0.1") || url.contains("localhost")) {
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("u", url);
            o.put("t", System.currentTimeMillis());
            JSONObject h = new JSONObject();
            if (headers != null) {
                for (Map.Entry<String, String> en : headers.entrySet()) {
                    if (en.getKey() != null && en.getValue() != null) {
                        h.put(en.getKey(), en.getValue());
                    }
                }
            }
            o.put("h", h);
            Hawk.put(cacheKey(sessionKey), o.toString());
            rememberCacheSession(sessionKey);
            Log.i(TAG, "url cache put " + sessionKey + " -> " + url);
        } catch (Throwable t) {
            Log.w(TAG, "cache put fail: " + t);
        }
    }

    public void removeCached(String sessionKey) {
        if (TextUtils.isEmpty(sessionKey)) {
            return;
        }
        try {
            Hawk.delete(cacheKey(sessionKey));
        } catch (Throwable ignored) {
        }
    }

    public void clearAllCache() {
        try {
            // Hawk has no prefix scan; cache keys are also recorded in a list.
            ArrayList<String> keys = Hawk.get(CACHE_PREFIX + "keys", new ArrayList<String>());
            for (String k : keys) {
                Hawk.delete(CACHE_PREFIX + MD5.string2MD5(k));
            }
            keys.clear();
            Hawk.put(CACHE_PREFIX + "keys", keys);
        } catch (Throwable ignored) {
        }
    }

    private void rememberCacheSession(String sessionKey) {
        try {
            ArrayList<String> keys = Hawk.get(CACHE_PREFIX + "keys", new ArrayList<String>());
            if (!keys.contains(sessionKey)) {
                keys.add(sessionKey);
                if (keys.size() > 200) {
                    keys.remove(0);
                }
                Hawk.put(CACHE_PREFIX + "keys", keys);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ fallbacks

    /** Pick the next parser to try, or null when all have been tried. */
    public ParseBean nextParse(String currentName) {
        try {
            if (!TextUtils.isEmpty(currentName)) {
                triedParses.add(currentName);
            }
            List<ParseBean> all = ApiConfig.get().getParseBeanList();
            if (all == null || all.isEmpty()) {
                return null;
            }
            ParseBean fallback = null;
            for (ParseBean pb : all) {
                if (pb == null || TextUtils.isEmpty(pb.getName()) || TextUtils.isEmpty(pb.getUrl())) {
                    continue;
                }
                if (pb.getName().equals(currentName) || triedParses.contains(pb.getName())) {
                    continue;
                }
                // Prefer JSON parsers (type 1/4) because sniffing (type 0) is slow.
                if (pb.getType() == 1 || pb.getType() == 4) {
                    triedParses.add(pb.getName());
                    return pb;
                }
                if (fallback == null) {
                    fallback = pb;
                }
            }
            if (fallback != null) {
                triedParses.add(fallback.getName());
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Pick the next line (seriesFlag) to try, or null when exhausted. */
    public String nextFlag(VodInfo info, String currentFlag) {
        try {
            if (info == null || info.seriesMap == null || info.seriesMap.isEmpty()) {
                return null;
            }
            if (!TextUtils.isEmpty(currentFlag)) {
                triedFlags.add(currentFlag);
            }
            for (String flag : info.seriesMap.keySet()) {
                if (TextUtils.isEmpty(flag) || flag.equals(currentFlag) || triedFlags.contains(flag)) {
                    continue;
                }
                List<VodInfo.VodSeries> list = info.seriesMap.get(flag);
                if (list == null || list.isEmpty()) {
                    continue;
                }
                triedFlags.add(flag);
                return flag;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Pick the next site candidate from the latest aggregated search result.
     * Matches the title (exact normalized, then contains) and skips current
     * and already-tried (sourceKey,id) pairs.
     */
    public Movie.Video nextSite(Context ctx, String title, String currentSource, String currentId) {
        try {
            List<Movie.Video> list = SearchResultStore.getVideos(ctx);
            if (list == null || list.isEmpty() || TextUtils.isEmpty(title)) {
                return null;
            }
            triedSites.add((currentSource == null ? "" : currentSource) + "|"
                    + (currentId == null ? "" : currentId));
            String target = norm(title);
            // pass 1: exact title match; pass 2: fuzzy contains
            for (int pass = 0; pass < 2; pass++) {
                for (Movie.Video v : list) {
                    if (v == null || TextUtils.isEmpty(v.sourceKey) || TextUtils.isEmpty(v.id)) {
                        continue;
                    }
                    String site = v.sourceKey + "|" + v.id;
                    if (triedSites.contains(site)) {
                        continue;
                    }
                    String vn = norm(v.name);
                    boolean match = pass == 0 ? vn.equals(target)
                            : (vn.contains(target) || target.contains(vn));
                    if (!match) {
                        continue;
                    }
                    triedSites.add(site);
                    return v;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("[\\s\\p{Punct}·：:，,。.！!？?、\\-—_（）()《》【】\\[\\]]", "")
                .toLowerCase();
    }
}

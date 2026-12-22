package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.AbsJson;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Lightweight pre-flight probe for search result candidates: checks whether a
 * candidate is actually reachable / playable WITHOUT starting playback and
 * without downloading the media body.
 *
 * Step 1 - find candidate playable URLs:
 *   a) if the search result already carries play URLs (urlBean.infoList), use
 *      the first episode URL of each line directly;
 *   b) otherwise (most CatVod spiders omit vod_play_url in search results)
 *      resolve the candidate via the source's detail call, and for spider
 *      (type 3) / type 4 sources also run the same playerContent / play call
 *      the player would use to turn the line into the final media URL.
 *   This "b)" step is only triggered for cards that stay visible on screen
 *   (debounced in the adapter), so big result sets and fast scrolling do not
 *   flood spiders / network.
 *
 * Step 2 - cheap HTTP probe per URL:
 *   1) HEAD request (no body): 2xx + video/playlist Content-Type -> OK.
 *   2) If HEAD is blocked (403/405/5xx), ambiguous type, or claims text/html:
 *      GET with `Range: bytes=0-2047` and sniff the first bytes (#EXTM3U /
 *      ftyp / FLV / MKV / TS sync / RIFF-AVI / .RMF), rejecting HTML / JSON /
 *      images / plain text.
 *   Any URL OK -> green; all failed -> red; probing -> gray; unprobeable
 *   (magnet / parse-page / drive links) -> hidden.
 *
 * Efficiency guards: 3 worker threads, short timeouts, bounded probes per
 * search, URL + detail result cache with TTL, cancellation when a new search
 * starts, and lazy probing of visible cards.
 */
public class SourceProbeManager {
    public static final int STATE_UNKNOWN = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_OK = 2;
    public static final int STATE_FAIL = 3;

    public interface Listener {
        void onProbeStateChanged();
    }

    private static final String TAG = "XiriBridge";
    private static final int MAX_CONCURRENT = 3;
    private static final int MAX_PROBES_PER_GENERATION = 400;
    private static final int MAX_URLS_PER_VIDEO = 2;
    private static final int SNIFF_BYTES = 2048;
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;
    private static final int CACHE_MAX = 800;
    private static final long DETAIL_TIMEOUT_SECONDS = 6;
    private static final long PLAY_TIMEOUT_SECONDS = 5;

    private static final SourceProbeManager INSTANCE = new SourceProbeManager();

    public static SourceProbeManager get() {
        return INSTANCE;
    }

    private static class LineRef {
        String flag = "";
        String url = "";
        JSONObject header;

        LineRef(String flag, String url) {
            this.flag = flag == null ? "" : flag;
            this.url = url == null ? "" : url;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(MAX_CONCURRENT);
    private final ExecutorService detailExecutor = Executors.newCachedThreadPool();
    private final AtomicInteger generation = new AtomicInteger(0);
    private final AtomicInteger submitted = new AtomicInteger(0);
    private final List<Call> runningCalls = new ArrayList<>();
    private final Map<String, List<Movie.Video>> resolving = new HashMap<>();
    private final Map<String, String> extendCache = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Listener listener;

    private final LinkedHashMap<String, long[]> cache = new LinkedHashMap<String, long[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > CACHE_MAX;
        }
    };

    // OkHttp 3.12: short timeouts, never retry a failed HEAD/GET (probe must be cheap)
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build();

    private SourceProbeManager() {
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** Abort queued/running probes (a new search is starting). */
    public void cancelAll() {
        generation.incrementAndGet();
        submitted.set(0);
        synchronized (resolving) {
            resolving.clear();
        }
        synchronized (runningCalls) {
            for (Call c : runningCalls) {
                try {
                    c.cancel();
                } catch (Throwable ignored) {
                }
            }
            runningCalls.clear();
        }
    }

    public void probe(final Movie.Video video) {
        if (video == null) return;
        try {
            final List<String> urls = pickProbeUrls(video);
            if (!urls.isEmpty()) {
                probeMediaUrls(video, urls);
            } else {
                probeViaDetail(video);
            }
        } catch (Throwable t) {
            Log.w(TAG, "probe schedule fail: " + t);
        }
    }

    // ------------------------------------------------------------------ direct media URL probe

    private void probeMediaUrls(final Movie.Video video, final List<String> urls) {
        boolean allCached = true;
        int cachedOk = 0;
        for (String u : urls) {
            Integer st = getCached(u);
            if (st == null) {
                allCached = false;
            } else if (st == STATE_OK) {
                cachedOk++;
            }
        }
        if (cachedOk > 0) {
            applyState(video, STATE_OK);
            return;
        }
        if (allCached) {
            applyState(video, STATE_FAIL);
            return;
        }
        if (video.probeState == STATE_LOADING) return;
        if (submitted.get() >= MAX_PROBES_PER_GENERATION) return;
        submitted.incrementAndGet();
        final int gen = generation.get();
        applyState(video, STATE_LOADING);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                if (gen != generation.get()) return;
                int result = STATE_FAIL;
                try {
                    for (String u : urls) {
                        if (gen != generation.get()) return;
                        Integer c = getCached(u);
                        int r;
                        if (c != null) {
                            r = c;
                        } else {
                            r = doProbe(u, null);
                            putCached(u, r);
                        }
                        if (r == STATE_OK) {
                            result = STATE_OK;
                            break;
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "probe error: " + t);
                }
                final int finalResult = result;
                if (gen != generation.get()) return;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation.get()) return;
                        applyState(video, finalResult);
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ detail-resolved probe

    private void probeViaDetail(final Movie.Video video) {
        if (TextUtils.isEmpty(video.sourceKey) || TextUtils.isEmpty(video.id)) {
            return; // nothing to probe, keep hidden
        }
        final String key = video.sourceKey + "|" + video.id;
        Integer cached = getDetailCached(key);
        if (cached != null) {
            applyState(video, cached);
            return;
        }
        synchronized (resolving) {
            List<Movie.Video> watchers = resolving.get(key);
            if (watchers != null) {
                if (!containsIdentity(watchers, video)) watchers.add(video);
                setStateSilently(video, STATE_LOADING);
                return;
            }
            if (submitted.get() >= MAX_PROBES_PER_GENERATION) return;
            watchers = new ArrayList<>();
            watchers.add(video);
            resolving.put(key, watchers);
            submitted.incrementAndGet();
        }
        final int gen = generation.get();
        applyState(video, STATE_LOADING);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                int result = STATE_FAIL;
                try {
                    if (gen == generation.get()) {
                        result = resolveAndProbeDetail(video, gen);
                    } else {
                        result = STATE_UNKNOWN;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "detail probe error: " + t);
                    result = STATE_FAIL;
                }
                Log.i(TAG, "probe detail " + key + " -> " + result);
                finishDetailProbe(key, gen, result);
            }
        });
    }

    private static boolean containsIdentity(List<Movie.Video> list, Movie.Video v) {
        for (Movie.Video x : list) {
            if (x == v) return true;
        }
        return false;
    }

    private void finishDetailProbe(String key, int gen, int result) {
        List<Movie.Video> watchers;
        synchronized (resolving) {
            watchers = resolving.remove(key);
        }
        if (gen != generation.get()) return;
        putDetailCached(key, result);
        final List<Movie.Video> list = watchers;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (gen != generation.get()) return;
                boolean changed = false;
                if (list != null) {
                    for (Movie.Video v : list) {
                        if (v != null && v.probeState != result) {
                            v.probeState = result;
                            changed = true;
                        }
                    }
                }
                if (changed) notifyListener();
            }
        });
    }

    private int resolveAndProbeDetail(Movie.Video video, int gen) {
        SourceBean sb = null;
        try {
            sb = ApiConfig.get().getSource(video.sourceKey);
        } catch (Throwable ignored) {
        }
        if (sb == null) return STATE_FAIL;
        String body = fetchDetailBody(sb, video.id);
        if (gen != generation.get()) return STATE_UNKNOWN;
        if (body == null) return STATE_FAIL;
        List<LineRef> lines = extractLinesFromDetail(body);
        if (lines.isEmpty()) return STATE_UNKNOWN;

        int result = STATE_FAIL;
        int probed = 0;
        int type = sb.getType();
        for (LineRef ln : lines) {
            if (gen != generation.get()) return STATE_UNKNOWN;
            String target = null;
            Map<String, String> headers = null;
            if (type == 3) {
                JSONObject jo = resolvePlayerContent(sb, ln.flag, ln.url);
                if (jo == null) continue;
                target = jo.optString("url", "");
                headers = parseHeader(jo.optJSONObject("header"));
                if (TextUtils.isEmpty(target) || !target.startsWith("http")) {
                    // parse/jx only, no direct media url
                    continue;
                }
                Object parseObj = jo.opt("parse");
                boolean needParse = false;
                if (parseObj instanceof Boolean) needParse = (Boolean) parseObj;
                else if (parseObj instanceof Number) needParse = ((Number) parseObj).intValue() != 0;
                else if (parseObj instanceof String) needParse = "1".equals(parseObj) || "true".equalsIgnoreCase((String) parseObj);
                if (needParse && !isMediaExt(target)) {
                    // vip parse page: can't judge with a plain HTTP probe
                    continue;
                }
            } else if (type == 4) {
                target = resolveType4PlayUrl(sb, ln.flag, ln.url);
                if (TextUtils.isEmpty(target) || !target.startsWith("http")) continue;
            } else {
                target = ln.url;
            }
            if (!target.startsWith("http://") && !target.startsWith("https://")) continue;
            int r = probeUrlCached(target, headers, gen);
            if (r == STATE_OK) return STATE_OK;
            if (r == STATE_FAIL) probed++;
        }
        if (result != STATE_OK && probed > 0) result = STATE_FAIL;
        else if (probed == 0) result = STATE_UNKNOWN;
        return result;
    }

    private int probeUrlCached(String url, Map<String, String> headers, int gen) {
        if (gen != generation.get()) return STATE_UNKNOWN;
        String cacheKey = url;
        if (headers != null && !headers.isEmpty()) {
            try {
                cacheKey = url + "#h" + new JSONObject(new LinkedHashMap<>(headers)).toString().hashCode();
            } catch (Throwable ignored) {
            }
        }
        Integer c = getCached(cacheKey);
        if (c != null) return c;
        int r = doProbe(url, headers);
        putCached(cacheKey, r);
        return r;
    }

    private JSONObject resolvePlayerContent(SourceBean sb, String flag, String url) {
        try {
            final Spider sp = ApiConfig.get().getCSP(sb);
            if (sp == null) return null;
            final String f = flag;
            final String u = url;
            Future<String> fut = detailExecutor.submit(new Callable<String>() {
                @Override
                public String call() {
                    try {
                        return sp.playerContent(f, u, ApiConfig.get().getVipParseFlags());
                    } catch (Throwable t) {
                        return null;
                    }
                }
            });
            String json;
            try {
                json = fut.get(PLAY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                try {
                    fut.cancel(true);
                } catch (Throwable ignored) {
                }
                return null;
            } catch (Throwable t) {
                return null;
            }
            if (TextUtils.isEmpty(json)) return null;
            return new JSONObject(json);
        } catch (Throwable t) {
            return null;
        }
    }

    private String resolveType4PlayUrl(SourceBean sb, String flag, String url) {
        Response resp = null;
        Call call = null;
        try {
            HttpUrl base = HttpUrl.parse(sb.getApi());
            if (base == null) return null;
            HttpUrl.Builder b = base.newBuilder();
            b.addQueryParameter("play", url);
            b.addQueryParameter("flag", flag);
            String ext = resolvedExtend(sb.getExt());
            if (!TextUtils.isEmpty(ext)) b.addQueryParameter("extend", ext);
            Request req = new Request.Builder().url(b.build())
                    .header("User-Agent", UA.random())
                    .header("Accept", "*/*")
                    .build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null || !resp.isSuccessful() || resp.body() == null) return null;
            JSONObject jo = new JSONObject(resp.body().string());
            return jo.optString("url", "");
        } catch (Throwable t) {
            return null;
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Map<String, String> parseHeader(JSONObject o) {
        if (o == null) return null;
        Map<String, String> out = new HashMap<>();
        try {
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, null);
                if (!TextUtils.isEmpty(k) && v != null) out.put(k, v);
            }
        } catch (Throwable ignored) {
        }
        return out.isEmpty() ? null : out;
    }

    private String fetchDetailBody(SourceBean sb, String id) {
        int type = sb.getType();
        if (type == 3) {
            try {
                final Spider sp = ApiConfig.get().getCSP(sb);
                if (sp == null) return null;
                final List<String> ids = new ArrayList<>();
                ids.add(id);
                Future<String> f = detailExecutor.submit(new Callable<String>() {
                    @Override
                    public String call() {
                        try {
                            return sp.detailContent(ids);
                        } catch (Throwable t) {
                            return null;
                        }
                    }
                });
                try {
                    return f.get(DETAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    try {
                        f.cancel(true);
                    } catch (Throwable ignored) {
                    }
                    return null;
                } catch (Throwable t) {
                    return null;
                }
            } catch (Throwable t) {
                return null;
            }
        } else if (type == 0 || type == 1 || type == 4) {
            Response resp = null;
            Call call = null;
            try {
                HttpUrl base = HttpUrl.parse(sb.getApi());
                if (base == null) return null;
                HttpUrl.Builder b = base.newBuilder();
                b.addQueryParameter("ac", type == 0 ? "videolist" : "detail");
                b.addQueryParameter("ids", id);
                String ext = resolvedExtend(sb.getExt());
                if (!TextUtils.isEmpty(ext)) b.addQueryParameter("extend", ext);
                if (type == 4) b.addQueryParameter("quick", "false");
                Request req = new Request.Builder().url(b.build())
                        .header("User-Agent", UA.random())
                        .header("Accept", "*/*")
                        .build();
                call = client.newCall(req);
                track(call);
                resp = call.execute();
                if (resp == null || !resp.isSuccessful() || resp.body() == null) return null;
                return resp.body().string();
            } catch (Throwable t) {
                return null;
            } finally {
                if (call != null) untrack(call);
                if (resp != null) {
                    try {
                        resp.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private String resolvedExtend(String ext) {
        if (TextUtils.isEmpty(ext)) return ext;
        if (!ext.startsWith("http://") && !ext.startsWith("https://")) return ext;
        String cached = extendCache.get(ext);
        if (cached != null) return cached;
        Response resp = null;
        Call call = null;
        try {
            Request req = new Request.Builder().url(ext)
                    .header("User-Agent", UA.random())
                    .header("Accept", "*/*")
                    .build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null || !resp.isSuccessful() || resp.body() == null) return ext;
            String s = resp.body().string();
            if (!TextUtils.isEmpty(s)) {
                if (extendCache.size() > 64) extendCache.clear();
                extendCache.put(ext, s);
                return s;
            }
        } catch (Throwable ignored) {
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return ext;
    }

    private List<LineRef> extractLinesFromDetail(String body) {
        List<LineRef> out = new ArrayList<>();
        if (TextUtils.isEmpty(body)) return out;
        String trimmed = body.trim();
        AbsXml ax = null;
        if (trimmed.startsWith("<")) {
            try {
                XStream xstream = new XStream(new DomDriver());
                xstream.autodetectAnnotations(true);
                xstream.processAnnotations(AbsXml.class);
                xstream.ignoreUnknownElements();
                xstream.allowTypes(new Class[]{AbsXml.class});
                if (trimmed.contains("<year></year>")) {
                    trimmed = trimmed.replace("<year></year>", "<year>0</year>");
                }
                if (trimmed.contains("<state></state>")) {
                    trimmed = trimmed.replace("<state></state>", "<state>0</state>");
                }
                ax = (AbsXml) xstream.fromXML(trimmed);
            } catch (Throwable t) {
                Log.w(TAG, "detail xml parse fail: " + t);
            }
        } else {
            try {
                AbsJson aj = new Gson().fromJson(trimmed, new TypeToken<AbsJson>() {
                }.getType());
                if (aj != null) ax = aj.toAbsXml();
            } catch (Throwable t) {
                Log.w(TAG, "detail json parse fail: " + t);
            }
        }
        if (ax == null || ax.movie == null || ax.movie.videoList == null) return out;
        for (Movie.Video v : ax.movie.videoList) {
            if (v == null) continue;
            if (v.urlBean == null || v.urlBean.infoList == null) continue;
            LinkedHashMap<String, LineRef> direct = new LinkedHashMap<>();
            LinkedHashMap<String, LineRef> others = new LinkedHashMap<>();
            for (Movie.Video.UrlBean.UrlInfo info : v.urlBean.infoList) {
                if (info == null || TextUtils.isEmpty(info.urls)) continue;
                String first = firstEpisodeUrl(info.urls);
                if (TextUtils.isEmpty(first)) continue;
                if (!first.startsWith("http://") && !first.startsWith("https://")) continue;
                if (first.contains("127.0.0.1") || first.contains("localhost")) continue;
                if (direct.containsKey(first) || others.containsKey(first)) continue;
                LineRef ref = new LineRef(info.flag, first);
                if (isMediaExt(first)) direct.put(first, ref);
                else others.put(first, ref);
            }
            for (LineRef r : direct.values()) {
                if (out.size() >= MAX_URLS_PER_VIDEO) break;
                out.add(r);
            }
            for (LineRef r : others.values()) {
                if (out.size() >= MAX_URLS_PER_VIDEO) break;
                out.add(r);
            }
            if (!out.isEmpty()) break;
        }
        return out;
    }

    // ------------------------------------------------------------------ state helpers

    private void applyState(Movie.Video v, int state) {
        if (v == null) return;
        if (v.probeState == state) return;
        v.probeState = state;
        notifyListener();
    }

    private void setStateSilently(Movie.Video v, int state) {
        if (v == null) return;
        if (v.probeState == STATE_UNKNOWN) v.probeState = state;
    }

    private void notifyListener() {
        final Listener l = listener;
        if (l == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                l.onProbeStateChanged();
            } catch (Throwable ignored) {
            }
        } else {
            main.post(new Runnable() {
                @Override
                public void run() {
                    Listener cur = listener;
                    if (cur != null) {
                        try {
                            cur.onProbeStateChanged();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ URL picking

    /**
     * Collect candidate URLs from a search result: first episode URL of each
     * line (UrlInfo), media-looking URLs first, deduplicated, capped.
     */
    public static List<String> pickProbeUrls(Movie.Video video) {
        List<String> out = new ArrayList<>();
        if (video == null || video.urlBean == null || video.urlBean.infoList == null) return out;
        List<String> direct = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (Movie.Video.UrlBean.UrlInfo info : video.urlBean.infoList) {
            if (info == null || TextUtils.isEmpty(info.urls)) continue;
            String first = firstEpisodeUrl(info.urls);
            if (TextUtils.isEmpty(first)) continue;
            if (!first.startsWith("http://") && !first.startsWith("https://")) continue;
            if (first.contains("127.0.0.1") || first.contains("localhost")) continue;
            if (direct.contains(first) || others.contains(first)) continue;
            if (isMediaExt(first)) direct.add(first);
            else others.add(first);
        }
        for (String u : direct) {
            if (out.size() >= MAX_URLS_PER_VIDEO) break;
            out.add(u);
        }
        for (String u : others) {
            if (out.size() >= MAX_URLS_PER_VIDEO) break;
            out.add(u);
        }
        return out;
    }

    public static String firstEpisodeUrl(String urls) {
        if (TextUtils.isEmpty(urls)) return null;
        String first = urls.split("#")[0];
        if (first == null) return null;
        first = first.trim();
        if (first.startsWith("http://") || first.startsWith("https://")) return first;
        int idx = first.indexOf('$');
        if (idx >= 0 && idx + 1 < first.length()) {
            return first.substring(idx + 1).trim();
        }
        return first;
    }

    // ------------------------------------------------------------------ cache

    private synchronized Integer getCached(String key) {
        long[] v = cache.get(key);
        if (v == null) return null;
        if (System.currentTimeMillis() - v[1] > CACHE_TTL_MS) {
            cache.remove(key);
            return null;
        }
        return (int) v[0];
    }

    private synchronized void putCached(String key, int state) {
        if (state != STATE_OK && state != STATE_FAIL) return;
        cache.put(key, new long[]{state, System.currentTimeMillis()});
    }

    private synchronized Integer getDetailCached(String key) {
        long[] v = cache.get("detail:" + key);
        if (v == null) return null;
        if (System.currentTimeMillis() - v[1] > CACHE_TTL_MS) {
            cache.remove("detail:" + key);
            return null;
        }
        return (int) v[0];
    }

    private synchronized void putDetailCached(String key, int state) {
        if (state < STATE_UNKNOWN || state > STATE_FAIL) return;
        cache.put("detail:" + key, new long[]{state, System.currentTimeMillis()});
    }

    // ------------------------------------------------------------------ network probe

    private void track(Call call) {
        synchronized (runningCalls) {
            runningCalls.add(call);
        }
    }

    private void untrack(Call call) {
        synchronized (runningCalls) {
            runningCalls.remove(call);
        }
    }

    private Request.Builder applyHeaders(Request.Builder b, Map<String, String> headers) {
        if (headers != null && !headers.isEmpty()) {
            try {
                Headers.Builder hb = new Headers.Builder();
                boolean hasUA = false;
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    if ("user-agent".equalsIgnoreCase(e.getKey())) hasUA = true;
                    hb.add(e.getKey(), e.getValue());
                }
                if (!hasUA) hb.add("User-Agent", UA.random());
                hb.add("Accept", "*/*");
                b.headers(hb.build());
                return b;
            } catch (Throwable ignored) {
            }
        }
        return b.header("User-Agent", UA.random()).header("Accept", "*/*");
    }

    private int doProbe(String url, Map<String, String> headers) {
        boolean inconclusive = false;
        try {
            Request req = applyHeaders(new Request.Builder().url(url).head(), headers).build();
            Call call = client.newCall(req);
            track(call);
            Response resp = null;
            try {
                resp = call.execute();
                if (resp == null) return STATE_FAIL;
                int code = resp.code();
                String ct = lower(resp.header("Content-Type"));
                long len = -1;
                try {
                    if (resp.body() != null) len = resp.body().contentLength();
                } catch (Throwable ignored) {
                }
                if (code == 200 || code == 206) {
                    if (isMediaContentType(ct)) {
                        return len == 0 ? STATE_FAIL : STATE_OK;
                    }
                    if (ct.contains("text/html") || ct.contains("application/json")
                            || ct.contains("text/xml") || ct.contains("application/xml")) {
                        // anti-leech / error page, or just a mislabeled playlist: verify the first bytes
                        return rangeGetProbe(url, headers);
                    }
                    if (ct.isEmpty() || ct.contains("text/plain") || ct.contains("octet-stream")
                            || ct.contains("binary") || ct.contains("download")) {
                        if (isMediaExt(url) && len != 0) return STATE_OK;
                        return rangeGetProbe(url, headers);
                    }
                    return rangeGetProbe(url, headers);
                }
                if (code == 404 || code == 410 || code == 401) return STATE_FAIL;
                // 400 / 403 / 405 / 416 / 5xx: HEAD may be blocked, verify with a tiny GET
                inconclusive = true;
            } finally {
                untrack(call);
                if (resp != null) {
                    try {
                        resp.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            // DNS failure / connection refused / TLS error / timeout: GET would fail too
            return STATE_FAIL;
        }
        return inconclusive ? rangeGetProbe(url, headers) : STATE_FAIL;
    }

    private int rangeGetProbe(String url, Map<String, String> headers) {
        Response resp = null;
        Call call = null;
        try {
            Request.Builder rb = new Request.Builder().url(url).get()
                    .header("Range", "bytes=0-" + (SNIFF_BYTES - 1));
            Request req = applyHeaders(rb, headers).build();
            call = client.newCall(req);
            track(call);
            resp = call.execute();
            if (resp == null) return STATE_FAIL;
            int code = resp.code();
            String ct = lower(resp.header("Content-Type"));
            if (code != 200 && code != 206) return STATE_FAIL;
            byte[] buf = new byte[SNIFF_BYTES];
            int n = 0;
            ResponseBody body = resp.body();
            if (body != null) {
                InputStream in = body.byteStream();
                try {
                    while (n < buf.length) {
                        int r = in.read(buf, n, buf.length - n);
                        if (r <= 0) break;
                        n += r;
                    }
                } finally {
                    try {
                        body.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            return evaluateContent(code, ct, url, buf, n);
        } catch (Throwable t) {
            return STATE_FAIL;
        } finally {
            if (call != null) untrack(call);
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private int evaluateContent(int code, String ct, String url, byte[] b, int n) {
        if (code != 200 && code != 206) return STATE_FAIL;
        if (n <= 0) return isMediaContentType(ct) ? STATE_OK : STATE_FAIL;
        if (startsWithM3u8(b, n)) return STATE_OK;
        if (isImageMagic(b, n)) return STATE_FAIL;
        if (isHtmlOrJson(b, n)) return STATE_FAIL;
        if (isMediaMagic(b, n)) return STATE_OK;
        if (isMediaContentType(ct)) return STATE_OK;
        if ((ct.contains("octet-stream") || ct.contains("binary") || ct.isEmpty()) && isMediaExt(url)) {
            return STATE_OK;
        }
        return STATE_FAIL;
    }

    // ------------------------------------------------------------------ format sniffing

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    private static boolean isMediaContentType(String ct) {
        if (ct == null || ct.isEmpty()) return false;
        return ct.contains("video/") || ct.contains("audio/") || ct.contains("mpegurl")
                || ct.contains("m3u8") || ct.contains("mp2t") || ct.contains("dash+xml")
                || ct.contains("x-flv") || ct.contains("flash-video") || ct.contains("vnd.ms-asf");
    }

    private static boolean isMediaExt(String url) {
        if (url == null) return false;
        String u = url.toLowerCase();
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h > 0) u = u.substring(0, h);
        String[] exts = {".m3u8", ".mp4", ".m4v", ".mkv", ".flv", ".ts", ".webm", ".mov",
                ".avi", ".rmvb", ".rm", ".mpd", ".wmv", ".mpg", ".mpeg", ".3gp", ".f4v"};
        for (String e : exts) {
            if (u.endsWith(e)) return true;
        }
        return false;
    }

    private static boolean startsWithM3u8(byte[] b, int n) {
        int i = 0;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;
        while (i < n && (b[i] == ' ' || b[i] == '\n' || b[i] == '\r' || b[i] == '\t')) i++;
        byte[] magic = "#EXTM3U".getBytes();
        if (n - i < magic.length) return false;
        for (int j = 0; j < magic.length; j++) {
            if (b[i + j] != magic[j]) return false;
        }
        return true;
    }

    private static boolean isImageMagic(byte[] b, int n) {
        if (n >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return true;
        if (n >= 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return true;
        if (n >= 4 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return true;
        if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true;
        return false;
    }

    private static boolean isHtmlOrJson(byte[] b, int n) {
        int i = 0;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) i = 3;
        while (i < n && (b[i] == ' ' || b[i] == '\n' || b[i] == '\r' || b[i] == '\t')) i++;
        if (i >= n) return false;
        int c = b[i] & 0xFF;
        return c == '<' || c == '{' || c == '[';
    }

    private static boolean isMediaMagic(byte[] b, int n) {
        // MP4 / MOV / M4V: ....ftyp
        if (n >= 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return true;
        // MKV / WebM
        if (n >= 4 && (b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
                && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) return true;
        // FLV
        if (n >= 3 && b[0] == 'F' && b[1] == 'L' && b[2] == 'V') return true;
        // AVI (RIFF; WEBP rejected earlier by isImageMagic)
        if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') return true;
        // RMVB / RM
        if (n >= 4 && b[0] == '.' && b[1] == 'R' && b[2] == 'M' && b[3] == 'F') return true;
        // MPEG-TS sync byte
        if (n >= 1 && (b[0] & 0xFF) == 0x47) return true;
        return false;
    }
}

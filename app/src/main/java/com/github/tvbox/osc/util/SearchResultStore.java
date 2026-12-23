package com.github.tvbox.osc.util;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.bean.Movie;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * In-memory holder for the latest aggregated search results so that the
 * auto-change-site fallback and the voice AUTO_PLAY receiver can pick a
 * candidate without re-searching. Falls back to the voice_search.json file
 * written by FastSearchActivity (useful after process restart).
 */
public class SearchResultStore {
    private static final String TAG = "VoiceBridge";
    private static volatile String title = "";
    private static volatile List<Movie.Video> videos = new ArrayList<>();

    public static synchronized void set(String searchTitle, List<Movie.Video> list) {
        title = searchTitle == null ? "" : searchTitle;
        videos = list == null ? new ArrayList<Movie.Video>() : new ArrayList<>(list);
    }

    public static String getTitle() {
        return title;
    }

    public static synchronized List<Movie.Video> getVideos(Context ctx) {
        if (videos != null && !videos.isEmpty()) {
            return new ArrayList<>(videos);
        }
        // fall back to the file written by FastSearchActivity
        List<Movie.Video> loaded = loadFromFile(ctx);
        if (loaded != null && !loaded.isEmpty()) {
            videos = loaded;
            return new ArrayList<>(loaded);
        }
        return new ArrayList<>();
    }

    private static File resultFile(Context ctx) {
        if (ctx == null) {
            return null;
        }
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) {
            dir = ctx.getFilesDir();
        }
        return dir == null ? null : new File(dir, "voice_search.json");
    }

    public static List<Movie.Video> loadFromFile(Context ctx) {
        List<Movie.Video> out = new ArrayList<>();
        try {
            File f = resultFile(ctx);
            if (f == null || !f.exists()) {
                return out;
            }
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 4 * 1024 * 1024)];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            in.close();
            String json = new String(buf, 0, off, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (root == null || !root.isJsonArray()) {
                return out;
            }
            JsonArray arr = root.getAsJsonArray();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                Movie.Video v = new Movie.Video();
                v.sourceKey = o.has("sourceKey") ? o.get("sourceKey").getAsString() : "";
                v.id = o.has("id") ? o.get("id").getAsString() : "";
                v.name = o.has("name") ? o.get("name").getAsString() : "";
                v.year = o.has("year") ? o.get("year").getAsInt() : 0;
                v.note = o.has("note") ? o.get("note").getAsString() : "";
                v.type = o.has("type") ? o.get("type").getAsString() : "";
                v.pic = o.has("pic") ? o.get("pic").getAsString() : "";
                if (!TextUtils.isEmpty(v.sourceKey) && !TextUtils.isEmpty(v.id)) {
                    out.add(v);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "load search result file fail: " + t);
        }
        return out;
    }
}

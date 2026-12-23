package com.github.tvbox.osc.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.util.SearchResultStore;

import java.util.List;

/**
 * Voice assistant auto-play bridge.
 *
 * Actions:
 *   com.github.tvbox.osc.action.AUTO_PLAY
 *       extras: title (required unless sourceKey+id given), index (default 0),
 *               episode (default 0), optional playFlag, optional sourceKey+id
 *       Picks the index-th candidate from the latest aggregated search result
 *       and opens DetailActivity with autoPlay enabled.
 *
 *   com.github.tvbox.osc.action.OPEN_AND_PLAY
 *       extras: sourceKey, id (required), episode (default 0), optional playFlag
 *       Opens the detail page directly and starts playback.
 *
 * Result callback (broadcast):
 *   com.github.tvbox.osc.action.AUTO_PLAY_RESULT
 *       extras: ok (boolean), message, title, sourceKey, id, episode
 */
public class AutoPlayReceiver extends BroadcastReceiver {
    private static final String TAG = "VoiceBridge";
    public static final String ACTION_AUTO_PLAY = "com.github.tvbox.osc.action.AUTO_PLAY";
    public static final String ACTION_OPEN_AND_PLAY = "com.github.tvbox.osc.action.OPEN_AND_PLAY";
    public static final String ACTION_RESULT = "com.github.tvbox.osc.action.AUTO_PLAY_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (!ACTION_AUTO_PLAY.equals(act) && !ACTION_OPEN_AND_PLAY.equals(act)) return;
        try {
            String title = intent.getStringExtra("title");
            String sourceKey = intent.getStringExtra("sourceKey");
            String id = intent.getStringExtra("id");
            int episode = Math.max(0, intent.getIntExtra("episode", 0));
            String playFlag = intent.getStringExtra("playFlag");

            if (ACTION_AUTO_PLAY.equals(act) && (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(id))) {
                int index = Math.max(0, intent.getIntExtra("index", 0));
                List<Movie.Video> list = SearchResultStore.getVideos(context);
                if (list == null || list.isEmpty()) {
                    reply(context, false, "没有可用的搜索结果", title, sourceKey, id, episode);
                    return;
                }
                if (index >= list.size()) {
                    index = list.size() - 1;
                }
                Movie.Video v = list.get(index);
                if (v == null || TextUtils.isEmpty(v.sourceKey) || TextUtils.isEmpty(v.id)) {
                    reply(context, false, "搜索结果无效", title, sourceKey, id, episode);
                    return;
                }
                sourceKey = v.sourceKey;
                id = v.id;
                if (TextUtils.isEmpty(title)) {
                    title = v.name;
                }
                Log.i(TAG, "AUTO_PLAY index=" + index + " -> " + sourceKey + "/" + id
                        + " name=" + v.name + " total=" + list.size());
            }

            if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(id)) {
                reply(context, false, "缺少 sourceKey/id", title, sourceKey, id, episode);
                return;
            }

            Intent detail = new Intent(context, DetailActivity.class);
            detail.putExtra("id", id);
            detail.putExtra("sourceKey", sourceKey);
            detail.putExtra("autoplay", true);
            detail.putExtra("episode", episode);
            if (!TextUtils.isEmpty(title)) detail.putExtra("title", title);
            if (!TextUtils.isEmpty(playFlag)) detail.putExtra("playFlag", playFlag);
            detail.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(detail);
            reply(context, true, "正在打开详情并自动播放", title, sourceKey, id, episode);
        } catch (Throwable t) {
            Log.w(TAG, "auto play fail", t);
            reply(context, false, "自动播放失败: " + t, intent.getStringExtra("title"),
                    intent.getStringExtra("sourceKey"), intent.getStringExtra("id"),
                    intent.getIntExtra("episode", 0));
        }
    }

    private void reply(Context context, boolean ok, String msg, String title,
                       String sourceKey, String id, int episode) {
        try {
            Intent i = new Intent(ACTION_RESULT);
            i.putExtra("ok", ok);
            i.putExtra("message", msg == null ? "" : msg);
            i.putExtra("title", title == null ? "" : title);
            i.putExtra("sourceKey", sourceKey == null ? "" : sourceKey);
            i.putExtra("id", id == null ? "" : id);
            i.putExtra("episode", episode);
            context.sendBroadcast(i);
            Log.i(TAG, "AUTO_PLAY_RESULT ok=" + ok + " " + msg);
        } catch (Throwable ignored) {
        }
    }
}

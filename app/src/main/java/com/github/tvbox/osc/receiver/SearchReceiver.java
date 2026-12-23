package com.github.tvbox.osc.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.ui.activity.FastSearchActivity;
import com.github.tvbox.osc.ui.activity.SearchActivity;
import com.github.tvbox.osc.util.AppManager;

import org.greenrobot.eventbus.EventBus;

/**
 * Voice assistant / external search bridge.
 *
 * Supported actions:
 *   android.content.movie.search.Action  (legacy TVBox voice bridge)
 *   com.github.tvbox.osc.action.SEARCH   (alias)
 *   com.github.tvbox.osc.action.VOICE_PLAY (search and auto-play top result)
 *
 * Extras: "title" (preferred) or "keyword"; "autoplay" (boolean, optional).
 *
 * Behaviour: reuse FastSearchActivity (aggregated search page) when it is
 * already alive, otherwise launch it with the keyword. Falls back to the
 * legacy SearchActivity only when explicitly requested via extra
 * "legacy"=true.
 */
public class SearchReceiver extends BroadcastReceiver {
    public static final String action = "android.content.movie.search.Action";
    public static final String actionAlias = "com.github.tvbox.osc.action.SEARCH";
    public static final String actionVoicePlay = "com.github.tvbox.osc.action.VOICE_PLAY";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (!action.equals(act) && !actionAlias.equals(act) && !actionVoicePlay.equals(act)) return;
        if (intent.getExtras() == null) return;

        String title = intent.getExtras().getString("title");
        if (title == null || title.trim().isEmpty()) {
            title = intent.getExtras().getString("keyword");
        }
        if (title == null || title.trim().isEmpty()) return;
        title = title.trim();

        boolean legacy = intent.getExtras().getBoolean("legacy", false);
        boolean autoplay = actionVoicePlay.equals(act)
                || intent.getExtras().getBoolean("autoplay", false);

        if (legacy) {
            if (AppManager.getInstance().getActivity(SearchActivity.class) != null) {
                AppManager.getInstance().backActivity(SearchActivity.class);
                EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_SEARCH, title));
            } else {
                Intent newIntent = new Intent(context, SearchActivity.class);
                newIntent.putExtra("title", title);
                newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(newIntent);
            }
            return;
        }

        if (AppManager.getInstance().getActivity(FastSearchActivity.class) != null) {
            FastSearchActivity.pendingAutoPlay = autoplay;
            AppManager.getInstance().backActivity(FastSearchActivity.class);
            EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_SEARCH, title));
        } else {
            Intent newIntent = new Intent(context, FastSearchActivity.class);
            newIntent.putExtra("title", title);
            newIntent.putExtra("autoplay", autoplay);
            newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(newIntent);
        }
    }
}

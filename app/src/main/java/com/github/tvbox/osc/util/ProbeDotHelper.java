package com.github.tvbox.osc.util;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.Movie;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Binds the probe state dot at the top-right corner of the poster and lazily
 * triggers the probe for cards that actually stay visible on screen.
 *
 * State updates never rebind the adapter / notifyDataSetChanged: the activity
 * passes the changed Video list and only the dots of views currently attached
 * to the RecyclerView are recolored in place (background drawable is reused).
 */
public final class ProbeDotHelper {
    private static final int COLOR_OK = 0xFF3DD68C;
    private static final int COLOR_FAIL = 0xFFE5484D;
    private static final int COLOR_LOADING = 0xFF9AA0A6;
    private static final long SETTLE_DELAY_MS = 350;

    private ProbeDotHelper() {
    }

    /** Recolor the always-present dot in place; never change visibility or layout. */
    public static void bind(View dot, Movie.Video item) {
        if (dot == null || item == null) return;
        int state = item.probeState;
        int color;
        if (state == SourceProbeManager.STATE_OK) {
            color = COLOR_OK;
        } else if (state == SourceProbeManager.STATE_FAIL) {
            color = COLOR_FAIL;
        } else {
            color = COLOR_LOADING;
        }
        Drawable bg = dot.getBackground();
        if (bg == null) {
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(color);
            gd.setStroke(2, 0xCCFFFFFF);
            dot.setBackground(gd);
            return;
        }
        // XML backgrounds share a ConstantState across cards; mutate() is required
        // so recoloring one dot does not recolor every dot on screen.
        bg.mutate();
        if (bg instanceof GradientDrawable) {
            ((GradientDrawable) bg).setColor(color);
        }
    }

    /**
     * Bind the dot and schedule probing once the card has stayed attached for a
     * short moment, so fast scrolling does not flood spiders / network with
     * requests for cards that fly by. Both direct-URL and detail-based probes
     * go through the same settle delay.
     */
    public static void bindAndProbe(final View dot, final Movie.Video item) {
        bind(dot, item);
        if (dot == null || item == null) return;
        try {
            // A recycled view may still carry a pending task for its previous item.
            Object prev = dot.getTag(R.id.vProbeDot);
            if (prev instanceof Runnable) dot.removeCallbacks((Runnable) prev);
            dot.setTag(R.id.vProbeDot, null);
            if (item.probeState != SourceProbeManager.STATE_UNKNOWN) return;
            final Runnable[] task = new Runnable[1];
            task[0] = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (dot.getTag(R.id.vProbeDot) == task[0] && dot.isAttachedToWindow()
                                && item.probeState == SourceProbeManager.STATE_UNKNOWN
                                && !SourceProbeManager.get().isPaused()) {
                            SourceProbeManager.get().probe(item);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            dot.setTag(R.id.vProbeDot, task[0]);
            dot.postDelayed(task[0], SETTLE_DELAY_MS);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Recolor only the dots of views currently attached to the grid whose item
     * is in {@code changed}. O(visible children), never touches the adapter.
     */
    public static void applyChanged(RecyclerView rv, List<Movie.Video> data, List<Movie.Video> changed) {
        if (rv == null || data == null || changed == null || changed.isEmpty()) return;
        try {
            if (rv.getVisibility() != View.VISIBLE) return;
            int childCount = rv.getChildCount();
            if (childCount <= 0) return;
            Set<Movie.Video> changedSet = Collections.newSetFromMap(new IdentityHashMap<Movie.Video, Boolean>());
            changedSet.addAll(changed);
            for (int i = 0; i < childCount; i++) {
                View child = rv.getChildAt(i);
                if (child == null) continue;
                RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
                if (vh == null) continue;
                int pos = vh.getAdapterPosition();
                if (pos < 0 || pos >= data.size()) continue;
                Movie.Video item = data.get(pos);
                if (item == null || !changedSet.contains(item)) continue;
                View dot = child.findViewById(R.id.vProbeDot);
                if (dot != null) bind(dot, item);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Kick off probing for cards currently visible (called when the search has
     * finished and probing is un-paused). Runs after the next layout pass so
     * adapter positions are settled.
     */
    public static void probeVisible(final RecyclerView rv, final List<Movie.Video> data) {
        if (rv == null || data == null || data.isEmpty()) return;
        rv.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (rv.getVisibility() != View.VISIBLE || rv.getHeight() <= 0) return;
                    if (SourceProbeManager.get().isPaused()) return;
                    View focused = rv.getFocusedChild();
                    if (focused != null) probeChild(rv, data, focused);
                    int childCount = rv.getChildCount();
                    for (int i = 0; i < childCount; i++) {
                        View child = rv.getChildAt(i);
                        if (child == null || child == focused) continue;
                        probeChild(rv, data, child);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void probeChild(RecyclerView rv, List<Movie.Video> data, View child) {
        try {
            if (child.getBottom() <= 0 || child.getTop() >= rv.getHeight()) return;
            RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
            if (vh == null) return;
            int pos = vh.getAdapterPosition();
            if (pos < 0 || pos >= data.size()) return;
            Movie.Video item = data.get(pos);
            if (item != null && item.probeState == SourceProbeManager.STATE_UNKNOWN) {
                SourceProbeManager.get().probe(item);
            }
        } catch (Throwable ignored) {
        }
    }
}

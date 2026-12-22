package com.github.tvbox.osc.util;

import android.graphics.drawable.GradientDrawable;
import android.view.View;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.Movie;

/**
 * Binds the probe state dot at the top-right corner of the poster and lazily
 * triggers the probe for cards that actually stay visible on screen.
 */
public final class ProbeDotHelper {
    private static final int COLOR_OK = 0xFF3DD68C;
    private static final int COLOR_FAIL = 0xFFE5484D;
    private static final int COLOR_LOADING = 0xFF9AA0A6;
    private static final long SETTLE_DELAY_MS = 350;

    private ProbeDotHelper() {
    }

    public static void bind(View dot, Movie.Video item) {
        if (dot == null || item == null) return;
        int state = item.probeState;
        if (state == SourceProbeManager.STATE_UNKNOWN) {
            dot.setVisibility(View.INVISIBLE);
            return;
        }
        int color;
        if (state == SourceProbeManager.STATE_OK) {
            color = COLOR_OK;
        } else if (state == SourceProbeManager.STATE_FAIL) {
            color = COLOR_FAIL;
        } else {
            color = COLOR_LOADING;
        }
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        gd.setStroke(2, 0xCCFFFFFF);
        dot.setBackground(gd);
        dot.setVisibility(View.VISIBLE);
    }

    /**
     * Bind the dot and start probing. Items with direct media URLs are probed
     * immediately; items that need a detail lookup first are only probed after
     * the card has stayed attached for a short moment, so fast scrolling does
     * not flood spiders / network with requests for cards that fly by.
     */
    public static void bindAndProbe(final View dot, final Movie.Video item) {
        bind(dot, item);
        if (dot == null || item == null) return;
        try {
            if (item.probeState != SourceProbeManager.STATE_UNKNOWN) {
                SourceProbeManager.get().probe(item);
                return;
            }
            if (!SourceProbeManager.pickProbeUrls(item).isEmpty()) {
                SourceProbeManager.get().probe(item);
                return;
            }
            dot.setTag(R.id.vProbeDot, item);
            dot.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (dot.getTag(R.id.vProbeDot) == item && dot.isAttachedToWindow()
                                && item.probeState == SourceProbeManager.STATE_UNKNOWN) {
                            SourceProbeManager.get().probe(item);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, SETTLE_DELAY_MS);
        } catch (Throwable ignored) {
        }
    }
}

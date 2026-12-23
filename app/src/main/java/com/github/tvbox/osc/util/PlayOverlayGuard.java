package com.github.tvbox.osc.util;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Some spider jars inject their own overlay views into the player container
 * (e.g. a "danmu search" button whose 30x30 bitmap is blown up ~36x by an
 * imageMatrix, turning into a giant white ring on top of the video).
 *
 * This guard watches the play layout root: any view with an "aw_danmu*" tag,
 * or an anonymous full-screen ImageView carrying a tiny raw bitmap, is hidden
 * (GONE / non-focusable) as soon as it is added or detected by the periodic
 * re-scan.
 */
public final class PlayOverlayGuard {
    private static final String TAG = "VoiceBridge";
    private static final String BAD_TAG_PREFIX = "aw_danmu";
    private static final String HIDDEN_TAG = "aw_overlay_hidden";

    private PlayOverlayGuard() {
    }

    public static void install(View root) {
        if (!(root instanceof ViewGroup)) return;
        final ViewGroup vg = (ViewGroup) root;
        sanitizeTree(vg);
        try {
            vg.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    if (child == null) return;
                    try {
                        if (hideIfInjected(child)) return;
                        if (child instanceof ViewGroup) sanitizeTree((ViewGroup) child);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "overlay guard install listener fail: " + t);
        }
        // spiders / js callbacks may add the view after playback starts
        try {
            vg.postDelayed(new Runnable() {
                @Override
                public void run() {
                    sanitizeTree(vg);
                }
            }, 400);
            vg.postDelayed(new Runnable() {
                @Override
                public void run() {
                    sanitizeTree(vg);
                }
            }, 1500);
            vg.postDelayed(new Runnable() {
                @Override
                public void run() {
                    sanitizeTree(vg);
                }
            }, 4000);
        } catch (Throwable ignored) {
        }
    }

    public static void sanitizeTree(ViewGroup root) {
        if (root == null) return;
        try {
            int count = root.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = root.getChildAt(i);
                if (child == null) continue;
                if (hideIfInjected(child)) continue;
                if (child instanceof ViewGroup) sanitizeTree((ViewGroup) child);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hideIfInjected(View v) {
        try {
            if (v == null) return false;
            Object tag = v.getTag();
            if (HIDDEN_TAG.equals(tag)) return false;
            boolean bad = false;
            if (tag instanceof String && ((String) tag).startsWith(BAD_TAG_PREFIX)) {
                bad = true;
            } else if (v instanceof ImageView && v.getId() == View.NO_ID && isBlownUpSmallBitmap((ImageView) v)) {
                bad = true;
            }
            if (!bad) return false;
            v.setVisibility(View.GONE);
            v.setClickable(false);
            v.setFocusable(false);
            v.setEnabled(false);
            v.setTag(HIDDEN_TAG);
            Log.i(TAG, "overlay guard hid injected view: " + v.getClass().getName() + " tag=" + tag);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isBlownUpSmallBitmap(ImageView iv) {
        ViewGroup.LayoutParams lp = iv.getLayoutParams();
        if (lp == null) return false;
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            return false;
        }
        Drawable d = iv.getDrawable();
        if (!(d instanceof BitmapDrawable)) return false;
        Bitmap bm = ((BitmapDrawable) d).getBitmap();
        if (bm == null || bm.getWidth() > 128 || bm.getHeight() > 128) return false;
        // anonymous full-screen ImageView carrying a tiny raw bitmap: mis-scaled overlay
        return iv.getParent() instanceof FrameLayout;
    }
}

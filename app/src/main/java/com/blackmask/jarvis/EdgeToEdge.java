package com.blackmask.jarvis;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

/**
 * Edge-to-edge top (v4.9.59): transparent status bar so the nebula/storm
 * sky draws behind the clock/battery icons (Arif asked for the grey strip
 * at the top to become full screen). Icons stay white (dark sky, so the
 * LIGHT_STATUS_BAR flag is deliberately NOT set). Neither bar is hidden.
 * Content containers get top padding equal to the status bar height so
 * headers/cards sit below the icons exactly as before.
 */
final class EdgeToEdge {

    private EdgeToEdge() {}

    /** Window treatment only (for centered screens that need no padding). */
    static void apply(Activity activity) {
        Window w = activity.getWindow();
        // Dark window background: no white flash behind the transparent bar.
        w.setBackgroundDrawable(new ColorDrawable(0xFF0B1020));
        w.setStatusBarColor(Color.TRANSPARENT);
        // Match the bottom navigation / background bottom tone.
        w.setNavigationBarColor(0xFF0B1020);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
        View decor = w.getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    /**
     * Window treatment + pad every content sibling of a HomeBackgroundView
     * (the page pattern used across the app: FrameLayout [sky, content]),
     * so the sky fills the whole window while content starts below the
     * status icons. Call after setContentView.
     */
    static void applyWithSkyPages(Activity activity) {
        apply(activity);
        View root = activity.findViewById(android.R.id.content);
        if (root != null) padSkySiblings(root);
    }

    /** Window treatment + pad the given content views below the status bar. */
    static void applyAndPad(Activity activity, View... contents) {
        apply(activity);
        for (View v : contents) if (v != null) padTop(v);
    }

    private static void padSkySiblings(View view) {
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            boolean hasSky = false;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (group.getChildAt(i) instanceof HomeBackgroundView) {
                    hasSky = true;
                    break;
                }
            }
            if (hasSky) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (!(child instanceof HomeBackgroundView)) padTop(child);
                }
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                padSkySiblings(group.getChildAt(i));
            }
        }
    }

    private static void padTop(final View v) {
        final int baseTop = v.getPaddingTop();
        final int baseLeft = v.getPaddingLeft();
        final int baseRight = v.getPaddingRight();
        final int baseBottom = v.getPaddingBottom();
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            view.setPadding(baseLeft, baseTop + top, baseRight, baseBottom);
            return insets;
        });
        // Fallback in case insets are not dispatched (older OEM skins):
        // apply the standard status bar height once laid out, only if the
        // listener has not already padded beyond the base.
        v.post(() -> {
            if (v.getPaddingTop() == baseTop) {
                int id = v.getResources().getIdentifier(
                        "status_bar_height", "dimen", "android");
                int h = id > 0 ? v.getResources().getDimensionPixelSize(id) : 0;
                if (h > 0) v.setPadding(baseLeft, baseTop + h, baseRight, baseBottom);
            }
        });
        v.requestApplyInsets();
    }
}

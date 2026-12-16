package com.blackmask.jarvis;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

/**
 * Edge-to-edge (v4.9.59 top, v4.9.60 bottom): transparent status bar so
 * the nebula/storm sky draws behind the clock/battery icons, and the
 * layout extends behind the system navigation bar too. Icons stay
 * white (dark sky, so LIGHT_STATUS_BAR is deliberately NOT set).
 * Neither bar is hidden.
 *
 * v4.9.60 fix: v4.9.59 only padded the top, so on 3-button navigation
 * the system bar (triangle/circle/square) covered the app's own bottom
 * navigation footer. Now content also gets bottom padding equal to the
 * navigation-bar inset: on the main screen the bottom-nav container
 * itself is padded (its dark background still fills behind the system
 * buttons, the Home/Chat/Tools/Settings tabs sit fully above them),
 * and on full-screen pages the content sibling is padded top+bottom so
 * nothing hides behind either bar. The sky view is never padded, so it
 * keeps drawing full height behind everything. Gesture navigation
 * reports a small/zero bottom inset and simply gets that much padding.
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
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /**
     * Window treatment + pad content so nothing hides behind the system
     * bars. Page pattern across the app: FrameLayout [sky, content].
     * If the screen has its own bottom navigation (R.id.bottomNav, main
     * screen), that container takes the bottom inset and page contents
     * only need the top; otherwise content siblings take top+bottom.
     * Call after setContentView.
     */
    static void applyWithSkyPages(Activity activity) {
        apply(activity);
        View root = activity.findViewById(android.R.id.content);
        if (root == null) return;
        View bottomNav = root.findViewById(R.id.bottomNav);
        padSkySiblings(root, bottomNav == null);
        if (bottomNav != null) padInsets(bottomNav, false, true);
    }

    /** Window treatment + pad the given content views inside both bars. */
    static void applyAndPad(Activity activity, View... contents) {
        apply(activity);
        for (View v : contents) if (v != null) padInsets(v, true, true);
    }

    private static void padSkySiblings(View view, boolean padBottom) {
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
                    if (!(child instanceof HomeBackgroundView)) {
                        padInsets(child, true, padBottom);
                    }
                }
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                padSkySiblings(group.getChildAt(i), padBottom);
            }
        }
    }

    private static void padInsets(final View v, final boolean top, final boolean bottom) {
        final int baseTop = v.getPaddingTop();
        final int baseLeft = v.getPaddingLeft();
        final int baseRight = v.getPaddingRight();
        final int baseBottom = v.getPaddingBottom();
        final boolean[] gotInsets = {false};
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            gotInsets[0] = true;
            int t = top ? insets.getSystemWindowInsetTop() : 0;
            int b = bottom ? insets.getSystemWindowInsetBottom() : 0;
            view.setPadding(baseLeft, baseTop + t, baseRight, baseBottom + b);
            return insets;
        });
        // Fallback in case insets are not dispatched (older OEM skins):
        // apply the standard bar heights once laid out, only if the
        // listener has not already run.
        v.post(() -> {
            if (!gotInsets[0]) {
                int t = top ? dimen(v, "status_bar_height") : 0;
                int b = bottom ? dimen(v, "navigation_bar_height") : 0;
                if (t > 0 || b > 0) {
                    v.setPadding(baseLeft, baseTop + t, baseRight, baseBottom + b);
                }
            }
        });
        v.requestApplyInsets();
    }

    private static int dimen(View v, String name) {
        int id = v.getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? v.getResources().getDimensionPixelSize(id) : 0;
    }
}

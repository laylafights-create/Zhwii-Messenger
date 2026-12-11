package app.zhwiimessenger.extension;

import android.graphics.drawable.GradientDrawable;
import android.os.Build;

/**
 * #194 See-through tab bar. Messenger paints its floating tab bar's pill solid. With this on, the pill's fill, its
 * hairline and its shadow come back with part of their alpha, by the level picked under the switch, so the chats that
 * scroll under the pill show through it. The shadow goes down with the fill, since a full shadow would show as a dark
 * smudge through a see-through pill. The selected tab's highlight and the icons keep theirs. The pill's paint calls
 * color() with each of the three as it reads them back. Public, since the call comes from Messenger's own package.
 */
public final class SeeThroughTabBar {
    static final String KEY = "see_through_tab_bar";
    /** The level picked, one of [LEVELS]. Nothing saved means [STANDARD]. */
    static final String LEVEL = "see_through_tab_bar_level";
    /** The levels, the most solid first. */
    static final String[] LEVELS = {"frosted", "standard", "light", "clear", "glass"};
    /** How much of each color's own alpha a level keeps, in percent, by [LEVELS]. */
    static final int[] KEEPS = {85, 70, 50, 30, 30};
    static final String STANDARD = "standard";
    /** Liquid glass: a clear, lightly lit pill with a bright rim, instead of a plainly fainter one. */
    static final String GLASS = "glass";

    private SeeThroughTabBar() {}

    /** One of the pill's colors, as Messenger read it back to paint it. */
    public static int color(int color) {
        try {
            if (!Settings.enabled(KEY)) return color;
            String level = picked();
            if (GLASS.equals(level)) return glass(color);
            return withAlpha(color, keeps(level));
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't make the tab bar see-through", error);
            return color;
        }
    }

    /**
     * Liquid glass, told apart by what each of the pill's three colors is: the fill is opaque, the rim a faint
     * light hairline, the shadow a faint dark one. The fill turns mostly clear and picks up a little white so it
     * reads as a lit pane, the rim becomes a bright edge, and the shadow all but goes so it can't smudge the glass.
     */
    static int glass(int color) {
        int alpha = color >>> 24;
        if (alpha == 0) return color;
        if (alpha >= 0x80) {
            glassBase = color;
            return withAlpha(mix(color, 0xFFFFFF, 18), GLASS_FILL);
        }
        if (brightness(color) >= 128) return (Math.max(alpha, GLASS_RIM) << 24) | 0x00FFFFFF;
        return withAlpha(color, GLASS_SHADOW);
    }

    /** The pill's own fill as Messenger last painted it, which the glass sheen below is tinted from. */
    private static volatile int glassBase = 0xFF1C1C1E;

    /**
     * Called right after the pill's setColor, which clears any gradient. With liquid glass on, the flat fill becomes a
     * lit pane: a bright sheen along the top, a clear middle that lets the chats through, and a soft glow at the
     * bottom edge, the way iOS draws it. Messenger's own corner radius and size are untouched. Public, since the call
     * comes from Messenger's own package.
     */
    public static void drawable(GradientDrawable pill) {
        try {
            if (pill == null || !Settings.enabled(KEY) || !GLASS.equals(picked())) return;
            int base = glassBase;
            int top = withAlpha(mix(base | 0xFF000000, 0xFFFFFF, 70), SHEEN_TOP);
            int middle = withAlpha(mix(base | 0xFF000000, 0xFFFFFF, 12), SHEEN_MIDDLE);
            int bottom = withAlpha(mix(base | 0xFF000000, 0xFFFFFF, 40), SHEEN_BOTTOM);
            pill.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            if (Build.VERSION.SDK_INT >= 29) pill.setColors(new int[] {top, middle, middle, bottom}, new float[] {0f, 0.35f, 0.7f, 1f});
            else pill.setColors(new int[] {top, middle, bottom});
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't draw the liquid glass tab bar", error);
        }
    }

    /** Percent of 255 the sheen keeps at the top, the middle and the bottom of the pill. */
    static final int SHEEN_TOP = 34, SHEEN_MIDDLE = 8, SHEEN_BOTTOM = 18;

    /** Percent of the fill's alpha, of the rim's alpha out of 255, and of the shadow's alpha that glass keeps. */
    static final int GLASS_FILL = 30, GLASS_RIM = 0x73, GLASS_SHADOW = 35;

    private static int mix(int color, int toward, int percent) {
        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int from = (color >>> shift) & 0xFF, to = (toward >>> shift) & 0xFF;
            rgb |= (from + (to - from) * percent / 100) << shift;
        }
        return (color & 0xFF000000) | rgb;
    }

    private static int brightness(int color) {
        return (((color >> 16) & 0xFF) * 299 + ((color >> 8) & 0xFF) * 587 + (color & 0xFF) * 114) / 1000;
    }

    /** The color with [percent] of its own alpha, rounded, and its red, green and blue as they were. */
    static int withAlpha(int color, int percent) {
        int alpha = Math.round((color >>> 24) * percent / 100f);
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    /** The saved level, or [STANDARD] when nothing or something unknown is saved. */
    static String picked() {
        String saved = Settings.preferences == null ? null : Settings.preferences.getString(LEVEL, null);
        for (String level : LEVELS) if (level.equals(saved)) return level;
        return STANDARD;
    }

    static int keeps(String level) {
        for (int i = 0; i < LEVELS.length; i++) if (LEVELS[i].equals(level)) return KEEPS[i];
        return keeps(STANDARD);
    }
}

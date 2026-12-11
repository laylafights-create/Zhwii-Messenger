package app.zhwiimessenger.extension;

import android.annotation.TargetApi;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Translucent chat bars (#162). An iPhone's bars let the content run under them and show it blurred through the bar,
 * which is what the chat's top bar and message box do here: the messages are given the bars' room to scroll through,
 * each bar draws the messages behind it blurred, and the bar's own colour goes on top of that blur, so dark mode and a
 * custom theme still look like themselves.
 *
 * The bars are found by where they sit rather than by name: walking out from the message list, a view the list shares
 * a parent with that spans the parent's width and sits wholly above or below it is that side's bar, and the walk goes
 * on until it has both sides. Only the message list's own view grows into the bars' room. Everything else in the chat
 * keeps its place, the views around the list still cut it off at the bars' edges (so the only messages a bar shows are
 * the blurred ones it draws), and anything Messenger floats over the messages (the button back to the newest message)
 * is moved back out from under the bars. Messenger's bars are Litho views, and Litho puts its own colour back on a bar
 * whenever it mounts the bar again, so each frame a bar that lost its blur gets it back. Messenger paints the status
 * bar's room with a strip of its own outside the chat, and when that strip sits right on the top bar it's frosted too,
 * under the bar's colour, with the messages given its room as well, so the bar runs up to the top of the screen (#252).
 *
 * Nothing is kept but what was changed, so turning the switch off puts the chat back as it was. Needs Android 12, the
 * first version with a blur that costs nothing on the CPU. Public, since the call comes from Messenger's own chat
 * fragment.
 */
public final class IosBars {
    static final String KEY = "ios_bars";
    /** The switch under it: the message box floats over the messages as a rounded glass capsule. */
    static final String PILL = "ios_bars_floating_box";
    /**
     * The switch beside it: the capsule is drawn the Zhwii way, a lit glass pill with a soft white rim that turns accent
     * violet while you type, like the chat bar mock-up. It floats the box by itself, so [PILL] need not be on too.
     */
    static final String ZHWII = "ios_bars_zhwii_box";
    /** The capsule's room at each side and under it, and its largest corner radius, in dp. */
    static final int PILL_SIDE_DP = 8, PILL_BOTTOM_DP = 6, PILL_RADIUS_DP = 22;
    /** The room round the Zhwii capsule drawn in the top bar, in dp. */
    static final int TOP_INSET_DP = 6;
    /** How far the blur reaches, in dp. Wide enough to lose the text behind it, narrow enough to keep the colours. */
    static final int RADIUS_DP = 20;
    /** How much of the bar's own colour is kept over the blur, out of 255. */
    static final int TINT = 0xBF;
    /** A chat lays itself out constantly, so a walk waits at least this long after the last one. */
    static final long LOOK_MS = 400;
    /** Two views count as touching when their edges are this close, in pixels. */
    private static final int SLACK = 8;
    /** Of the parent's width, what a bar has to span. */
    private static final float WIDE = 0.9f;
    /** Of its parent's height, what a view floating over the messages may take before it counts as filling it. */
    private static final float TALL = 0.9f;

    /** The chat views already watched, so one view gets one listener. */
    private static final Set<View> watched = Collections.newSetFromMap(new WeakHashMap<>());
    /** What each watched chat had before its bars were changed. */
    private static final Map<View, Install> installs = new WeakHashMap<>();
    private static final Map<View, Long> lastLook = new WeakHashMap<>();
    /** The clock the walk paces itself by. Tests move it by hand. */
    static java.util.function.LongSupplier clock = android.os.SystemClock::uptimeMillis;
    /** Whether this phone can blur without the CPU. Tests answer for themselves. */
    static java.util.function.BooleanSupplier blurs = () -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;

    private IosBars() { }

    static void resetForTests() {
        watched.clear();
        installs.clear();
        lastLook.clear();
        clock = android.os.SystemClock::uptimeMillis;
        blurs = () -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    /** The chat fragment's view, on its way in. Called whether the switch is on or off. */
    public static void chatShown(Object fragment, View view) {
        try {
            if (view == null) return;
            if (watched.add(view)) {
                ViewTreeObserver.OnGlobalLayoutListener onLayout = () -> look(view, false);
                ViewTreeObserver.OnScrollChangedListener onScroll = () -> redraw(view);
                ViewTreeObserver.OnPreDrawListener onDraw = () -> {
                    upkeep(view);
                    return true;
                };
                view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View attached) {
                        listen(attached.getViewTreeObserver(), onLayout, onScroll, onDraw);
                        look(attached, true);
                    }

                    @Override public void onViewDetachedFromWindow(View detached) {
                        ViewTreeObserver observer = detached.getViewTreeObserver();
                        observer.removeOnGlobalLayoutListener(onLayout);
                        observer.removeOnScrollChangedListener(onScroll);
                        observer.removeOnPreDrawListener(onDraw);
                        restore(detached);
                    }
                });
                if (view.isAttachedToWindow()) listen(view.getViewTreeObserver(), onLayout, onScroll, onDraw);
            }
            if (view.isAttachedToWindow()) look(view, true);
        } catch (Throwable error) {
            Settings.hookFailed(KEY, "Can't look over the chat's bars", error);
        }
    }

    private static void listen(ViewTreeObserver observer, ViewTreeObserver.OnGlobalLayoutListener onLayout,
                               ViewTreeObserver.OnScrollChangedListener onScroll, ViewTreeObserver.OnPreDrawListener onDraw) {
        observer.addOnGlobalLayoutListener(onLayout);
        observer.addOnScrollChangedListener(onScroll);
        observer.addOnPreDrawListener(onDraw);
    }

    /**
     * Walks [chat] for its bars and gives them the blur, or puts them back when the switch is off. [now] walks whatever
     * the clock says, which is how a chat opening and a change in settings are answered at once.
     */
    static void look(View chat, boolean now) {
        try {
            if (chat == null) return;
            if (!blurs.getAsBoolean() || !active()) {
                restore(chat);
                return;
            }
            long at = clock.getAsLong();
            Long last = lastLook.get(chat);
            if (!now && last != null && at - last < LOOK_MS && installs.containsKey(chat)) return;
            lastLook.put(chat, at);
            // A chat whose bars are already frosted keeps the ones it was given: once the list has grown into their
            // room it no longer sits below the top bar, so a second search would never find that bar again.
            Install had = installs.get(chat);
            // Switching the capsule on or off starts the chat over, so margins and backgrounds go back first.
            if (had != null && (had.pill != floating() || had.zhwii != zhwii())) {
                restore(chat);
                had = null;
            }
            Bars bars = had != null && had.alive() ? had.bars : barsIn(chat);
            if (bars == null) {
                restore(chat);
                return;
            }
            View above = bars.growsUp() ? stripAbove(chat, bars.top) : null;
            View below = bars.growsDown() && (!floating() || zhwii()) ? stripBelow(bars.bottom) : null;
            if (install(chat, bars, above, below)) {
                if (Settings.wouldUse(KEY)) Settings.enabled(KEY);
                if (Settings.wouldUse(ZHWII)) Settings.enabled(ZHWII);
            }
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't look over the chat's bars", error);
        }
    }

    /**
     * Both bars and the strips over the top one and under the bottom one again, as the messages behind them move. A
     * strip sits outside the chat, so nothing else draws it again, and it kept the frame from before the list grew under
     * it: solid colour (#252).
     */
    static void redraw(View chat) {
        Install had = installs.get(chat);
        if (had == null) return;
        if (had.top != null) had.top.invalidate();
        if (had.bottom != null) had.bottom.invalidate();
        if (had.strip != null) had.strip.invalidate();
        if (had.below != null) had.below.invalidate();
    }

    /**
     * Before every frame. Litho can put its own colour back on a bar, or a new button over the messages, whenever it
     * likes, so each frame a bar that lost its blur gets it back and whatever floats over the messages is moved back out
     * from under the bars. Both are a few field reads once they're done.
     */
    static void upkeep(View chat) {
        Install had = installs.get(chat);
        if (had == null || had.broken) return;
        try {
            frostTop(had.top, had.list);
            if (had.zhwii && had.top != null) TelegramCalls.fold(had.top, had.top.getResources().getDisplayMetrics().density);
            if (had.zhwii) {
                try {
                    stretchWall(had, chat);
                    keepClear(had, chat);
                } catch (RuntimeException error) {
                    Settings.hookFailedPrivately(ZHWII, "Can't clear the solid bands round the glass", error);
                }
            }
            frostBox(had.bottom, had.list, had.pill);
            frostStrip(had.strip, had.band, false, had.top, had.list);
            frostStrip(had.below, had.bandBelow, true, had.bottom, had.list);
            ride(had);
        } catch (Throwable error) {
            had.broken = true;
            Settings.hookFailedPrivately(KEY, "Can't keep the chat's bars see-through", error);
        }
    }

    /**
     * The chat's message list, the bars, and how the list reaches them. [grown] is the view that grows into the bars'
     * room: the list itself, or the nearest view around it whose parent places it by its margins (the list Messenger
     * draws sits in Litho views, which place what they hold themselves). [topSide] and [bottomSide] are the views on the
     * way out from the list that each bar sits beside.
     */
    static final class Bars {
        final View list, grown, top, bottom, topSide, bottomSide;

        Bars(View list, View grown, View top, View bottom, View topSide, View bottomSide) {
            this.list = list;
            this.grown = grown;
            this.top = top;
            this.bottom = bottom;
            this.topSide = topSide;
            this.bottomSide = bottomSide;
        }

        /** Whether the list grows under the top bar: only when the grown view sits inside what the bar is beside. */
        boolean growsUp() {
            return top != null && grown != null && inside(grown, topSide);
        }

        boolean growsDown() {
            return bottom != null && grown != null && inside(grown, bottomSide);
        }
    }

    /**
     * The chat's bars, or null when the chat has neither. The walk starts at the message list and goes out: at each
     * parent, a sibling that spans the parent's width, is no taller than the list and sits wholly above or below it is
     * that side's bar. A side that's found stays found, and the walk carries on out for the other one, since Messenger
     * puts the message box right beside the messages and the top bar two levels further out.
     */
    static Bars barsIn(View chat) {
        View list = ChatJump.listIn(chat);
        if (list == null) return null;
        View grown = null, top = null, bottom = null, topSide = null, bottomSide = null;
        for (View node = list; node != null && node != chat && (top == null || bottom == null); ) {
            ViewParent parent = node.getParent();
            if (!(parent instanceof ViewGroup)) break;
            ViewGroup group = (ViewGroup) parent;
            if (grown == null && placesByMargins(group, node)) grown = node;
            Rect mine = bounds(node);
            View above = null, below = null;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                // The pinned message bar sits right under the chat's name, so it would read as the top bar.
                if (child == node || !child.isShown() || PinnedBar.isBar(child)) continue;
                Rect at = bounds(child);
                if (at.height() <= 0 || at.height() > mine.height() || at.width() < mine.width() * WIDE) continue;
                if (at.bottom <= mine.top + SLACK && (above == null || at.bottom > bounds(above).bottom)) above = child;
                if (at.top >= mine.bottom - SLACK && (below == null || at.top < bounds(below).top)) below = child;
            }
            if (top == null && above != null) {
                top = above;
                topSide = node;
            }
            if (bottom == null && below != null) {
                bottom = below;
                bottomSide = node;
            }
            node = group;
        }
        if (top == null && bottom == null) return null;
        return new Bars(list, grown, top, bottom, topSide, bottomSide);
    }

    /**
     * What paints the status bar's room right over the chat's top bar, or null (#252). Left alone it stays solid over a
     * see-through bar. It isn't in the chat. A chat opened on its own screen has Messenger's own strip there, a view
     * beside one of the chat's parents with nothing in it that spans the width, starts at the top of that parent and
     * ends where the top bar starts. A chat opened from the chat list has nothing there but the window, and then it's
     * the parent at the top of the window, whose background gets a band that high (see stripRoom).
     */
    static View stripAbove(View chat, View top) {
        if (chat == null || top == null) return null;
        Rect bar = bounds(top);
        if (bar.height() <= 0 || bar.width() <= 0) return null;
        int windowTop = bounds(chat.getRootView()).top;
        View inner = chat;
        for (ViewParent parent = chat.getParent(); parent instanceof ViewGroup; parent = parent.getParent()) {
            ViewGroup group = (ViewGroup) parent;
            Rect holder = bounds(group);
            boolean clear = true;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == inner || !child.isShown()) continue;
                Rect at = bounds(child);
                if (at.height() <= 0 || at.width() <= 0) continue;
                if (at.top < bar.top - SLACK && at.bottom > holder.top + SLACK) clear = false;
                if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) continue;
                if (at.height() > bar.height() || at.width() < bar.width() * WIDE) continue;
                if (at.top - holder.top <= SLACK && Math.abs(at.bottom - bar.top) <= SLACK) return child;
            }
            int band = bar.top - holder.top;
            if (holder.top - windowTop <= SLACK && band > SLACK) {
                return clear && band <= bar.height() && holder.width() >= bar.width() * WIDE ? group : null;
            }
            inner = group;
        }
        return null;
    }

    /** How much room [strip] adds over the top bar: its height, or for one of the chat's parents, the band over the bar. */
    static int stripRoom(View strip, View top) {
        if (strip == null || top == null) return 0;
        return inside(top, strip) ? bounds(top).top - bounds(strip).top : strip.getHeight();
    }

    /**
     * What paints the navigation bar's room right under the message box, or null (#251): stripAbove's twin at the
     * bottom, which stayed solid under a see-through message box. The walk goes out from the message box to the first
     * view around it that reaches further down. In there it's either a view with nothing in it that spans the width,
     * starts where the message box ends and ends at the bottom, or, when that view reaches the bottom of the window and
     * nothing else is in the band, the view itself, whose background gets the band (see stripRoomBelow).
     */
    static View stripBelow(View bottom) {
        if (bottom == null) return null;
        Rect bar = bounds(bottom);
        if (bar.height() <= 0 || bar.width() <= 0) return null;
        int windowBottom = bounds(bottom.getRootView()).bottom;
        View inner = bottom;
        for (ViewParent parent = bottom.getParent(); parent instanceof ViewGroup; parent = parent.getParent()) {
            ViewGroup group = (ViewGroup) parent;
            Rect holder = bounds(group);
            int band = holder.bottom - bar.bottom;
            if (band <= SLACK) {
                inner = group;
                continue;
            }
            boolean clear = true;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == inner || !child.isShown()) continue;
                Rect at = bounds(child);
                if (at.height() <= 0 || at.width() <= 0) continue;
                if (at.bottom > bar.bottom + SLACK && at.top < holder.bottom - SLACK) clear = false;
                if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) continue;
                if (at.height() > bar.height() || at.width() < bar.width() * WIDE) continue;
                if (holder.bottom - at.bottom <= SLACK && Math.abs(at.top - bar.bottom) <= SLACK) return child;
            }
            return clear && windowBottom - holder.bottom <= SLACK && band <= bar.height()
                && holder.width() >= bar.width() * WIDE ? group : null;
        }
        return null;
    }

    /** How much room [strip] adds under the message box: its height, or for a view around the box, the band under it. */
    static int stripRoomBelow(View strip, View bottom) {
        if (strip == null || bottom == null) return 0;
        return inside(bottom, strip) ? bounds(strip).bottom - bounds(bottom).bottom : strip.getHeight();
    }

    /** Whether [group] puts [child] where its margins say, so a negative margin lets the child reach past its edge. */
    private static boolean placesByMargins(ViewGroup group, View child) {
        if (!(child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return false;
        if (group instanceof FrameLayout || group instanceof LinearLayout || group instanceof RelativeLayout) return true;
        for (Class<?> type = group.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.equals("androidx.coordinatorlayout.widget.CoordinatorLayout") ||
                name.equals("androidx.constraintlayout.widget.ConstraintLayout")) return true;
        }
        return false;
    }

    /** Whether [view] is [outer] or sits somewhere inside it. */
    private static boolean inside(View view, View outer) {
        for (View at = view; at != null; ) {
            if (at == outer) return true;
            ViewParent parent = at.getParent();
            at = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private static Rect bounds(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return new Rect(at[0], at[1], at[0] + view.getWidth(), at[1] + view.getHeight());
    }

    /** What a chat had before its bars were changed, so every one of them can be given back exactly. */
    private static final class Install {
        final Bars bars;
        final View grown, list, top, bottom;
        /** The strip behind the status bar over the top bar, or null (see stripAbove). */
        final View strip;
        /** The strip behind the navigation bar under the message box, or null (see stripBelow). */
        final View below;
        final Float topZ, bottomZ;
        final ViewOutlineProvider topOutline, bottomOutline;
        final int topMargin, bottomMargin, padTop, padBottom;
        final boolean clipped;
        /**
         * The bars' and the strips' heights when this was built, and how far the list grew under each side, 0 for a
         * side it doesn't reach. On each side that's the bar and its strip together.
         */
        final int topHeight, bottomHeight, stripHeight, belowHeight, grewTop, grewBottom;
        /** Each strip's height when it's a view around its bar whose background frosts only that band, else 0. */
        final int band, bandBelow;
        /** What floats over the messages and was moved back out from under the bars: how far, and where it was left. */
        final Map<View, float[]> riders = new IdentityHashMap<>();
        boolean broken;
        /** The wallpaper stretched over the window, what it had before, and the parents told not to clip it. */
        View wall;
        float[] wallWas;
        final Map<ViewGroup, boolean[]> clips = new IdentityHashMap<>();
        /** Whether the message box was made a capsule, and whether its parent let it take margins. */
        final boolean pill, margined;
        /** Whether that capsule is the Zhwii one. */
        final boolean zhwii;
        /** Backgrounds taken off views on or behind the bars for the Zhwii look, to give back. */
        final Map<View, Drawable> cleared = new IdentityHashMap<>();
        /** Elevation and translation Z taken off the same views, so they cast no shadow round the glass: {elevation, z}. */
        final Map<View, float[]> lifted = new IdentityHashMap<>();
        /** When the views on and behind the bars were last looked for. */
        long swept;
        /** The window's own background while it is painted the chat's colour behind the navigation bar, and whose it is. */
        View paintedRoot;
        Drawable rootBackground;
        /** The margins added at each side and under the capsule, and the box's own from before. */
        final int side, gap, boxLeft, boxRight, boxBottom;

        Install(Bars bars, View strip, View below) {
            this.bars = bars;
            this.grown = bars.grown;
            this.list = bars.list;
            this.top = bars.top;
            this.bottom = bars.bottom;
            this.topZ = top != null ? top.getZ() : null;
            this.bottomZ = bottom != null ? bottom.getZ() : null;
            this.topOutline = top != null ? top.getOutlineProvider() : null;
            this.bottomOutline = bottom != null ? bottom.getOutlineProvider() : null;
            ViewGroup.MarginLayoutParams margins = grown != null && grown.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                ? (ViewGroup.MarginLayoutParams) grown.getLayoutParams() : null;
            boolean grows = margins != null && list.getParent() != null;
            this.topMargin = margins != null ? margins.topMargin : 0;
            this.bottomMargin = margins != null ? margins.bottomMargin : 0;
            this.padTop = list.getPaddingTop();
            this.padBottom = list.getPaddingBottom();
            this.clipped = list instanceof ViewGroup && ((ViewGroup) list).getClipToPadding();
            this.topHeight = top != null ? top.getHeight() : 0;
            this.bottomHeight = bottom != null ? bottom.getHeight() : 0;
            boolean up = grows && bars.growsUp();
            // The strip only goes see-through when the messages reach under it too, or it would show nothing but colour.
            this.strip = up ? strip : null;
            this.stripHeight = stripRoom(this.strip, top);
            this.band = this.strip != null && inside(top, this.strip) ? stripHeight : 0;
            this.grewTop = up ? topHeight + stripHeight : 0;
            this.pill = bottom != null && floating();
            this.zhwii = zhwii();
            ViewParent holder = bottom != null ? bottom.getParent() : null;
            boolean reaches = grows && bars.growsDown();
            // The Telegram look never floats the box by margins: whatever Messenger paints round it would show beside the
            // capsule. The box keeps its whole slot and paints all of it (see fillSlot), the capsule drawn inside.
            this.margined = pill && !zhwii && holder instanceof ViewGroup && placesByMargins((ViewGroup) holder, bottom);
            float density = list.getResources().getDisplayMetrics().density;
            this.side = margined ? Math.round(density * PILL_SIDE_DP) : 0;
            this.gap = margined ? Math.round(density * PILL_BOTTOM_DP) : 0;
            ViewGroup.MarginLayoutParams box = margined ? (ViewGroup.MarginLayoutParams) bottom.getLayoutParams() : null;
            this.boxLeft = box != null ? box.leftMargin : 0;
            this.boxRight = box != null ? box.rightMargin : 0;
            this.boxBottom = box != null ? box.bottomMargin : 0;
            boolean down = reaches;
            this.below = down ? below : null;
            this.belowHeight = stripRoomBelow(this.below, bottom);
            this.bandBelow = this.below != null && inside(bottom, this.below) ? belowHeight : 0;
            this.grewBottom = down ? bottomHeight + belowHeight + gap : 0;
        }

        boolean holds(Bars other, View otherStrip, View otherBelow) {
            return grown == other.grown && list == other.list && top == other.top && bottom == other.bottom &&
                (top == null || top.getHeight() == topHeight) && (bottom == null || bottom.getHeight() == bottomHeight) &&
                (grewTop == 0 || (strip == otherStrip && stripRoom(strip, top) == stripHeight)) &&
                (grewBottom == 0 || (below == otherBelow && stripRoomBelow(below, bottom) == belowHeight));
        }

        /** Whether the views this was built on are still the chat's. A rebuilt chat gets a fresh search. */
        boolean alive() {
            return list.getParent() != null && (grown == null || grown.getParent() != null) &&
                (top == null || (top.getParent() != null && top.isShown())) &&
                (bottom == null || (bottom.getParent() != null && bottom.isShown())) &&
                (strip == null || (strip.getParent() != null && strip.isShown())) &&
                (below == null || (below.getParent() != null && below.isShown()));
        }
    }

    /**
     * Gives the bars their blur and the list their room. False when the chat already has exactly this, which is most
     * layouts, since a chat lays itself out again for every message. A bar whose height changed is done over, so the
     * list's room always matches what the bars take.
     */
    private static boolean install(View chat, Bars bars, View strip, View below) {
        Install had = installs.get(chat);
        if (had != null && had.holds(bars, strip, below)) return false;
        if (had != null) restore(chat);
        Install install = new Install(bars, strip, below);
        installs.put(chat, install);
        frostTop(bars.top, bars.list);
        frostBox(bars.bottom, bars.list, install.pill);
        if (install.margined) {
            ViewGroup.MarginLayoutParams box = (ViewGroup.MarginLayoutParams) bars.bottom.getLayoutParams();
            box.leftMargin += install.side;
            box.rightMargin += install.side;
            box.bottomMargin += install.gap;
            bars.bottom.setLayoutParams(box);
        }
        frostStrip(install.strip, install.band, false, bars.top, bars.list);
        frostStrip(install.below, install.bandBelow, true, bars.bottom, bars.list);
        // Both bars draw over the messages that now run under them, and neither takes a shadow for being raised.
        raise(bars.top);
        raise(bars.bottom);
        if (install.grewTop > 0 || install.grewBottom > 0) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) bars.grown.getLayoutParams();
            margins.topMargin -= install.grewTop;
            margins.bottomMargin -= install.grewBottom;
            bars.list.setPadding(bars.list.getPaddingLeft(), install.padTop + install.grewTop,
                bars.list.getPaddingRight(), install.padBottom + install.grewBottom);
            if (bars.list instanceof ViewGroup) ((ViewGroup) bars.list).setClipToPadding(false);
            bars.grown.setLayoutParams(margins);
        }
        upkeep(chat);
        return true;
    }

    /**
     * [bar] draws the messages behind it blurred, with a see-through copy of its own colour over the blur. A bar that's
     * already frosted is left as it is, so this is also how a bar Litho gave its colour back to gets its blur again.
     */
    private static void frost(View bar, View list) {
        // The blur's render node needs Android 12; blurs says the same, but a test can swap blurs out.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || bar == null || bar.getBackground() instanceof Frost) return;
        Drawable own = bar.getBackground();
        Drawable backdrop = new Backdrop(list, bar, bar.getResources().getDisplayMetrics().density * RADIUS_DP, solid(own));
        bar.setBackground(new Frost(backdrop, own, faded(own, bar)));
    }

    /**
     * The top bar: the same frost as always, or with the Zhwii switch on separate glass pieces, as in the chat bar mock-up:
     * a circle behind the back button, a capsule behind the name and a capsule behind the buttons on the right, with the
     * messages showing between them. See [ZhwiiTopFrost].
     */
    private static void frostTop(View bar, View list) {
        if (!zhwii()) {
            frost(bar, list);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || bar == null || bar.getBackground() instanceof Frost) return;
        Drawable own = bar.getBackground();
        float density = bar.getResources().getDisplayMetrics().density;
        Drawable backdrop = new Backdrop(list, bar, density * RADIUS_DP, solid(own));
        bar.setBackground(new ZhwiiTopFrost(backdrop, own, bar, list, density, darkBox(own, bar)));
    }

    /** The wallpaper behind each message list, so the bars can draw it too. */
    private static final Map<View, WeakReference<View>> walls = new WeakHashMap<>();

    /**
     * The chat theme's picture only covers the room between Messenger's bars, which left flat colour under the glass.
     * Scales that view to cover the whole window. A transform, so Litho's layout is left alone.
     */
    private static void stretchWall(Install install, View chat) {
        View root = chat.getRootView();
        if (install.wall == null) {
            View wall = findWall(install.list, root);
            if (wall == null) return;
            install.wall = wall;
            install.wallWas = new float[] {wall.getScaleX(), wall.getScaleY(), wall.getTranslationX(),
                wall.getTranslationY(), wall.getPivotX(), wall.getPivotY()};
            for (ViewParent at = wall.getParent(); at instanceof ViewGroup && at != root; at = at.getParent()) {
                ViewGroup group = (ViewGroup) at;
                install.clips.put(group, new boolean[] {group.getClipChildren(), group.getClipToPadding()});
                group.setClipChildren(false);
                group.setClipToPadding(false);
            }
            walls.put(install.list, new WeakReference<>(wall));
        }
        View wall = install.wall;
        if (wall.getWidth() <= 0 || wall.getHeight() <= 0) return;
        Rect window = bounds(root);
        int[] at = new int[2];
        wall.getLocationOnScreen(at);
        float left = at[0] - wall.getTranslationX(), top = at[1] - wall.getTranslationY();
        float scale = Math.max(window.width() / (float) wall.getWidth(), window.height() / (float) wall.getHeight());
        wall.setPivotX(0f);
        wall.setPivotY(0f);
        wall.setScaleX(scale);
        wall.setScaleY(scale);
        wall.setTranslationX(window.exactCenterX() - wall.getWidth() * scale / 2f - left);
        wall.setTranslationY(window.exactCenterY() - wall.getHeight() * scale / 2f - top);
    }

    /** The nearest large leaf view drawn before (behind) the list or one of its parents, or null. */
    private static View findWall(View list, View root) {
        for (View node = list; node != root && node.getParent() instanceof ViewGroup; node = (View) node.getParent()) {
            ViewGroup group = (ViewGroup) node.getParent();
            for (int i = group.indexOfChild(node) - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                if (!child.isShown() || child.getWidth() < list.getWidth() * WIDE
                    || child.getHeight() < root.getHeight() / 2) continue;
                if (child instanceof ViewGroup && ((ViewGroup) child).getChildCount() > 0) continue;
                return child;
            }
        }
        return null;
    }

    /** How far the fade at the top and bottom of the screen reaches, in dp. */
    static final int FADE_DP = 120;

    /**
     * The soft fade at the top or bottom edge of the screen, in the chat's own colour. It is placed by the screen, so
     * the status bar strip and the bar under it each draw their part of one gradient with no seam.
     */
    private static void drawFade(Canvas canvas, Rect area, View into, View list, boolean low) {
        if (into == null || list == null || area.isEmpty()) return;
        int[] at = new int[2];
        into.getLocationOnScreen(at);
        Rect window = bounds(into.getRootView());
        float length = into.getResources().getDisplayMetrics().density * FADE_DP;
        float edge = (low ? window.bottom : window.top) - at[1];
        int color = baseColour(list, darkBox(null, into) ? 0xFF000000 : 0xFFFFFFFF) & 0x00FFFFFF;
        Paint paint = new Paint();
        paint.setShader(new android.graphics.LinearGradient(0f, edge, 0f, edge + (low ? -length : length),
            new int[] {color | 0xF2000000, color | 0xE6000000, color}, new float[] {0f, 0.25f, 1f},
            Shader.TileMode.CLAMP));
        canvas.drawRect(area, paint);
    }

    /** Draws the stretched wallpaper where it sits, in [into]'s coordinates. */
    private static void drawWall(Canvas canvas, View into, View list) {
        WeakReference<View> held = walls.get(list);
        View wall = held == null ? null : held.get();
        if (wall == null) return;
        int[] mine = new int[2], theirs = new int[2];
        into.getLocationOnScreen(mine);
        wall.getLocationOnScreen(theirs);
        int saved = canvas.save();
        canvas.translate(theirs[0] - mine[0], theirs[1] - mine[1]);
        canvas.scale(wall.getScaleX(), wall.getScaleY());
        wall.draw(canvas);
        canvas.restoreToCount(saved);
    }

    /** How long a look for solid views on and behind the bars waits after the last one, and how many views it may visit. */
    private static final long SWEEP_MS = 300;
    private static final int SWEEP_VIEWS = 900;

    /**
     * The Zhwii look's glass pieces only work when nothing solid is drawn behind them, but Messenger puts a solid colour
     * (and the shadow that goes with it) on more than the bars: the views inside a bar, the view that holds it, and the
     * strips beside it all paint a band of their own round the pieces, which showed as a white frame with a grey halo.
     * Every view that sits on a bar, and the strip under the message box, loses its background and its elevation (kept in
     * [install] to give back). The views already found are done again every frame, since Litho puts them back when it
     * mounts them again; the search for new ones runs a few times a second. The message list, and everything that holds
     * it, is left alone.
     */
    private static void keepClear(Install install, View chat) {
        for (View view : install.lifted.keySet()) flatten(install, view);
        long at = clock.getAsLong();
        if (install.swept != 0 && at - install.swept < SWEEP_MS) return;
        install.swept = at;
        // The band can sit outside the chat's own view, so the search starts a few parents out, no further.
        View start = chat;
        for (int up = 0; up < 4 && start.getParent() instanceof View; up++) start = (View) start.getParent();
        Rect window = bounds(chat.getRootView());
        for (View bar : new View[] {install.top, install.bottom}) {
            if (bar == null || bar.getWidth() <= 0 || bar.getHeight() <= 0) continue;
            sweep(install, start, bounds(bar), bar == install.bottom, window, new int[] {SWEEP_VIEWS}, 0);
        }
        // Under a message box the messages stop above, the window's own colour shows behind the navigation bar.
        View root = chat.getRootView();
        Integer base = install.bottom == null || install.paintedRoot != null ? null : baseColour(install.list, null);
        if (base != null && root != null && bounds(install.list).bottom <= bounds(install.bottom).top + SLACK) {
            install.paintedRoot = root;
            install.rootBackground = root.getBackground();
            root.setBackgroundColor(base);
        }
    }

    private static void sweep(Install install, View view, Rect bar, boolean low, Rect window, int[] budget, int depth) {
        if (budget[0]-- <= 0 || depth > 16 || view.getVisibility() != View.VISIBLE) return;
        if (view == install.list || view == install.grown || view == install.wall) return;
        Drawable background = view.getBackground();
        boolean solid = background != null && !(background instanceof Frost) && !(background instanceof RippleDrawable);
        if (view != install.top && view != install.bottom && (solid || view.getElevation() != 0f)
            && !(background instanceof Frost) && !inside(install.list, view)
            && touches(view.getWidth() > 0 && view.getHeight() > 0 ? bounds(view) : null, bar, low, install, window)) {
            flatten(install, view);
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) sweep(install, group.getChildAt(i), bar, low, window, budget, depth + 1);
    }

    /**
     * Whether a view at [at] is part of the bar's own paint: it sits on the bar (most of the narrower of the two is
     * inside the other, and it is no more than a couple of bars tall, so the chat itself is never taken), or, for the
     * message box, it is the strip under it that reaches the bottom of the window.
     */
    private static boolean touches(Rect at, Rect bar, boolean low, Install install, Rect window) {
        if (at == null || at.width() <= 0 || at.height() <= 0) return false;
        if (at.height() <= bar.height() * 2.6f && at.width() >= bar.width() * 0.5f) {
            int across = Math.min(at.right, bar.right) - Math.max(at.left, bar.left);
            int down = Math.min(at.bottom, bar.bottom) - Math.max(at.top, bar.top);
            if (across >= Math.min(at.width(), bar.width()) * 0.6f && down >= Math.min(at.height(), bar.height()) * 0.5f) return true;
        }
        return low && at.width() >= bar.width() * 0.9f && at.top >= bar.bottom - SLACK
            && at.top <= bar.bottom + install.gap + SLACK && at.bottom >= window.bottom - SLACK
            && at.height() <= bar.height();
    }

    /** Takes the background and the shadow off [view], once remembering what it had. */
    private static void flatten(Install install, View view) {
        Drawable background = view.getBackground();
        if (background != null && !(background instanceof Frost) && !(background instanceof RippleDrawable)) {
            if (!install.cleared.containsKey(view)) install.cleared.put(view, background);
            view.setBackground(null);
        }
        if (!install.lifted.containsKey(view)) install.lifted.put(view, new float[] {view.getElevation(), view.getTranslationZ()});
        if (view.getElevation() != 0f) view.setElevation(0f);
        if (view.getTranslationZ() != 0f) view.setTranslationZ(0f);
    }

    /**
     * When the messages don't run under [bar] (their view stops where the bar starts), what shows round the glass is
     * whatever the window has behind the bar, a white band across the chat's own colour. The bar then paints the chat's
     * own background over its room first: the colour, or a copy of the picture, of the first view around the list that
     * has one. Where the messages do run under the bar nothing is painted, so the glass still shows them.
     */
    static void fillSlot(Canvas canvas, Rect area, View bar, View list) {
        if (bar == null || list == null || area.isEmpty() || list.getWidth() <= 0) return;
        Rect mine = bounds(bar), theirs = bounds(list);
        int shared = Math.min(mine.bottom, theirs.bottom) - Math.max(mine.top, theirs.top);
        if (shared > SLACK) {
            showList(canvas, area, bar, list);
            return;
        }
        int steps = 0;
        for (ViewParent at = list.getParent(); at instanceof View && steps < 8; at = at.getParent(), steps++) {
            View view = (View) at;
            Drawable background = view.getBackground();
            if (background == null || background instanceof Frost) continue;
            if (background instanceof ColorDrawable) {
                Paint paint = new Paint();
                paint.setColor(((ColorDrawable) background).getColor() | 0xFF000000);
                canvas.drawRect(area, paint);
                return;
            }
            Drawable.ConstantState state = background.getConstantState();
            if (state == null) return;
            Drawable copy = state.newDrawable(bar.getResources()).mutate();
            Rect home = bounds(view);
            copy.setBounds(home.left - mine.left, Math.min(home.top, mine.top) - mine.top,
                home.right - mine.left, Math.max(home.bottom, mine.bottom) - mine.top);
            int saved = canvas.save();
            canvas.clipRect(area);
            copy.draw(canvas);
            canvas.restoreToCount(saved);
            return;
        }
    }

    /**
     * The messages themselves, sharp, over the whole of [area]: the glass pieces are cut out of them and blur what is
     * under them, and between the pieces the messages scroll by as they do under Telegram's bars. It also covers
     * whatever solid view Messenger left under the bar.
     */
    private static void showList(Canvas canvas, Rect area, View bar, View list) {
        if (!(canvas instanceof RecordingCanvas)) return;
        try {
            int[] mine = new int[2], theirs = new int[2];
            bar.getLocationOnScreen(mine);
            list.getLocationOnScreen(theirs);
            int saved = canvas.save();
            canvas.clipRect(area);
            drawWall(canvas, bar, list);
            canvas.translate(theirs[0] - mine[0], theirs[1] - mine[1]);
            list.draw(canvas);
            canvas.restoreToCount(saved);
        } catch (RuntimeException error) {
            Settings.hookFailedPrivately(ZHWII, "Can't draw the messages between the glass", error);
        }
    }

    /** Whether the message box is asked to float as a capsule. */
    static boolean floating() {
        return Settings.preferences != null && (Settings.preferences.getBoolean(PILL, false) || zhwii());
    }

    /**
     * Whether the like button stays off the message box: the Telegram-style look has none, its send button takes that place,
     * so turning that switch on turns this on with it. Messenger's own check for the button asks here first. Public, since
     * the call comes from Messenger's own package.
     */
    public static boolean hideLikeButton() {
        try {
            return Settings.wouldUse(ZHWII);
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    /** Whether the capsule is asked to look like Zhwii's chat bar. */
    static boolean zhwii() {
        return Settings.preferences != null && Settings.preferences.getBoolean(ZHWII, false);
    }

    /**
     * Whether the chat's bars are frosted at all: Translucent chat bars on, or the Telegram-style look on by itself,
     * which is its own switch in its own section and brings the frost along.
     */
    static boolean active() {
        return Settings.wouldUse(KEY) || Settings.wouldUse(ZHWII);
    }

    /** The message box's background: the capsule when [pill], else the same frost as the top bar. */
    private static void frostBox(View bar, View list, boolean pill) {
        if (!pill) {
            frost(bar, list);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || bar == null || bar.getBackground() instanceof Frost) return;
        Drawable own = bar.getBackground();
        float density = bar.getResources().getDisplayMetrics().density;
        Drawable backdrop = new Backdrop(list, bar, density * RADIUS_DP, solid(own));
        // A box whose parent ignores margins draws the capsule inset inside itself instead.
        Install had = null;
        for (Install install : installs.values()) if (install.bottom == bar) had = install;
        int inset = had != null && had.margined ? 0 : Math.round(density * 4);
        int insetX = had != null && had.margined ? 0 : Math.round(density * PILL_SIDE_DP);
        int insetY = had != null && had.margined ? 0 : Math.round(density * PILL_BOTTOM_DP);
        if (zhwii()) {
            bar.setBackground(new ZhwiiFrost(backdrop, own, bar, list, density, insetX, insetY, darkBox(own, bar)));
            redrawOnFocus(bar);
            return;
        }
        bar.setBackground(new PillFrost(backdrop, own, faded(own, bar), density, inset));
    }

    /** The views whose window already tells them when focus moves, so one window gets one listener. */
    private static final Set<ViewTreeObserver> focusWatched = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * The Zhwii capsule's ring follows focus, but a view's focus moving does not redraw its parent's background, so the
     * bar is asked to draw again whenever focus moves. The listener only holds the bar weakly.
     */
    private static void redrawOnFocus(View bar) {
        ViewTreeObserver observer = bar.getViewTreeObserver();
        if (observer == null || !observer.isAlive() || !focusWatched.add(observer)) return;
        WeakReference<View> weak = new WeakReference<>(bar);
        observer.addOnGlobalFocusChangeListener((was, now) -> {
            View shown = weak.get();
            if (shown != null) shown.invalidate();
        });
    }

    /** Whether the box sits on a dark chat: its own colour when that is solid, else the phone's night mode. */
    static boolean darkBox(Drawable own, View bar) {
        Integer color = solid(own);
        if (color != null) {
            return (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000 < 128;
        }
        int night = bar.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * [strip] draws the messages behind it blurred too, under a see-through copy of [bar]'s colour rather than its own,
     * so the bar looks like it runs on to the edge of the screen: the top bar up to the top (#252), the message box down
     * to the bottom when [low] (#251). A strip frosted from a colour the bar no longer has (a new chat theme) is done
     * again.
     */
    private static void frostStrip(View strip, int band, boolean low, View bar, View list) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || strip == null || bar == null) return;
        Drawable barOwn = bar.getBackground() instanceof Frost ? ((Frost) bar.getBackground()).own : bar.getBackground();
        Drawable now = strip.getBackground();
        if (now instanceof StripFrost && ((StripFrost) now).from == barOwn) return;
        Drawable own = now instanceof Frost ? ((Frost) now).own : now;
        Integer fallback = solid(barOwn) != null ? solid(barOwn) : solid(own);
        Drawable backdrop = new Backdrop(list, strip, strip.getResources().getDisplayMetrics().density * RADIUS_DP, fallback);
        strip.setBackground(new StripFrost(backdrop, own, zhwii() ? null : faded(barOwn != null ? barOwn : own, strip), barOwn, band, low, bar,
            zhwii() ? strip : null, list));
    }

    /** [drawable]'s colour when it's a colour nothing shows through, else null. */
    private static Integer solid(Drawable drawable) {
        if (!(drawable instanceof ColorDrawable)) return null;
        int color = ((ColorDrawable) drawable).getColor();
        return Color.alpha(color) == 0xFF ? color : null;
    }

    /**
     * What a bar's blur sits on (#251): the colour behind the messages, from the first view around the list with a
     * solid colour, up to the window's own. With none, [fallback], the bar's own colour. Where the list draws nothing
     * (no messages yet, the gap above the first one) the blur is see-through, and while the chat slides in over the
     * chat list that list showed through the bars.
     */
    static Integer baseColour(View list, Integer fallback) {
        for (ViewParent at = list.getParent(); at instanceof View; at = at.getParent()) {
            Integer color = solid(((View) at).getBackground());
            if (color != null) return color;
        }
        return fallback;
    }

    /**
     * [own] at the bar's see-through, as a copy, so the drawable Litho holds is never changed. One that can't be copied
     * is drawn through a see-through layer instead.
     */
    private static Drawable faded(Drawable own, View bar) {
        if (own == null) return null;
        Drawable.ConstantState state = own.getConstantState();
        Drawable copy = state != null ? state.newDrawable(bar.getResources()) : null;
        if (copy == null) return new Faded(own);
        copy = copy.mutate();
        copy.setAlpha(TINT);
        return copy;
    }

    /** A frosted bar's background: the blur, and the bar's colour over it. [own] is what the bar had, to give back. */
    static class Frost extends LayerDrawable {
        final Drawable own;

        Frost(Drawable backdrop, Drawable own, Drawable faded) {
            super(faded == null ? new Drawable[] {backdrop} : new Drawable[] {backdrop, faded});
            this.own = own;
        }
    }

    /** The frost cut to a rounded capsule with a hairline rim. Outside it the messages show as they are. */
    static final class PillFrost extends Frost {
        private final float radius;
        private final int inset;
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final RectF box = new RectF();

        PillFrost(Drawable backdrop, Drawable own, Drawable faded, float density, int inset) {
            super(backdrop, own, faded);
            this.radius = density * PILL_RADIUS_DP;
            this.inset = inset;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(density);
            // Mid grey at low strength reads on both a white and a dark chat.
            rim.setColor(0x40808090);
        }

        @Override public void draw(Canvas canvas) {
            box.set(getBounds());
            box.inset(inset, inset);
            if (box.isEmpty()) return;
            float round = Math.min(radius, box.height() / 2f);
            shape.rewind();
            shape.addRoundRect(box, round, round, Path.Direction.CW);
            int saved = canvas.save();
            canvas.clipPath(shape);
            super.draw(canvas);
            canvas.restoreToCount(saved);
            canvas.drawPath(shape, rim);
        }
    }

    /**
     * The Zhwii capsule: the blurred messages under a lit glass tint (white in a light chat, deep violet-grey in a dark
     * one), the pill cut to a 22 dp radius, a soft rim around it, and a 2 dp accent ring in place of the rim while the
     * message box has focus. Colours are the chat bar mock-up's own glass, rim and accent, light and dark.
     */
    static final class ZhwiiFrost extends Frost {
        static final int LIGHT_FILL = 0xD1FFFFFF, DARK_FILL = 0xD11A1A2A;
        static final int LIGHT_RIM = 0xCCFFFFFF, DARK_RIM = 0x17FFFFFF;
        static final int LIGHT_ACCENT = 0xFF5A3EF0, DARK_ACCENT = 0xFF9C8CFF;
        private final float radius, rimWidth, ringWidth;
        private final int insetX, insetY;
        private final boolean dark;
        private final WeakReference<View> bar, list;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final RectF box = new RectF();
        private final RectF edge = new RectF();

        ZhwiiFrost(Drawable backdrop, Drawable own, View bar, View list, float density, int insetX, int insetY, boolean dark) {
            super(backdrop, own, null);
            this.bar = new WeakReference<>(bar);
            this.list = new WeakReference<>(list);
            this.radius = density * PILL_RADIUS_DP;
            this.rimWidth = density;
            this.ringWidth = density * 2;
            this.insetX = insetX;
            this.insetY = insetY;
            this.dark = dark;
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(dark ? DARK_FILL : LIGHT_FILL);
            rim.setStyle(Paint.Style.STROKE);
        }

        @Override public void draw(Canvas canvas) {
            fillSlot(canvas, getBounds(), bar.get(), list.get());
            drawFade(canvas, getBounds(), bar.get(), list.get(), true);
            box.set(getBounds());
            box.inset(insetX, insetY);
            if (box.isEmpty()) return;
            float round = Math.min(radius, box.height() / 2f);
            shape.rewind();
            shape.addRoundRect(box, round, round, Path.Direction.CW);
            int saved = canvas.save();
            canvas.clipPath(shape);
            super.draw(canvas);
            canvas.drawPath(shape, fill);
            canvas.restoreToCount(saved);
            View shown = bar.get();
            boolean typing = shown != null && shown.hasFocus();
            // No rim at rest: a white hairline read as a white border on coloured chats. Only the ring while typing.
            if (!typing) return;
            float width = ringWidth;
            rim.setStrokeWidth(width);
            rim.setColor(typing ? (dark ? DARK_ACCENT : LIGHT_ACCENT) : (dark ? DARK_RIM : LIGHT_RIM));
            edge.set(box);
            edge.inset(width / 2f, width / 2f);
            float edgeRound = Math.max(0f, round - width / 2f);
            canvas.drawRoundRect(edge, edgeRound, edgeRound, rim);
        }
    }

    /**
     * The Zhwii top bar. Messenger's buttons are real clickable views, so each piece is placed from where they are: a
     * 40 dp circle round the left-most small button (back), a 44 dp capsule round the small buttons on the right half, and
     * a 42 dp capsule for the name filling the gap between them. Anything the walk can't find leaves that piece out, and
     * a bar with no buttons found at all gets one capsule. The pieces are worked out each time the bar draws, since
     * Litho moves its views about, and only the blur shows inside them.
     */
    static final class ZhwiiTopFrost extends Frost {
        private final WeakReference<View> bar, list;
        private final float density;
        private final boolean dark;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final RectF edge = new RectF();

        ZhwiiTopFrost(Drawable backdrop, Drawable own, View bar, View list, float density, boolean dark) {
            super(backdrop, own, null);
            this.bar = new WeakReference<>(bar);
            this.list = new WeakReference<>(list);
            this.density = density;
            this.dark = dark;
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(dark ? ZhwiiFrost.DARK_FILL : ZhwiiFrost.LIGHT_FILL);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(density);
            rim.setColor(dark ? ZhwiiFrost.DARK_RIM : ZhwiiFrost.LIGHT_RIM);
        }

        @Override public void draw(Canvas canvas) {
            View host = bar.get();
            fillSlot(canvas, getBounds(), host, list.get());
            drawFade(canvas, getBounds(), host, list.get(), false);
            List<RectF> pieces = host == null ? new ArrayList<>() : topPieces(host, density);
            if (pieces.isEmpty()) {
                RectF whole = new RectF(getBounds());
                whole.inset(density * TOP_INSET_DP, density * TOP_INSET_DP);
                if (whole.isEmpty()) return;
                pieces.add(whole);
            }
            shape.rewind();
            for (RectF piece : pieces) shape.addRoundRect(piece, piece.height() / 2f, piece.height() / 2f, Path.Direction.CW);
            int saved = canvas.save();
            canvas.clipPath(shape);
            super.draw(canvas);
            canvas.drawPath(shape, fill);
            canvas.restoreToCount(saved);
        }
    }

    /** The height of every glass piece in the top bar, in dp: the same for all three, as in the chat bar mock-up. */
    static final int PIECE_DP = 40;

    /**
     * The glass pieces of the top bar in the bar's own coordinates, from where its buttons sit: a circle round the back
     * button, a circle (one button) or capsule (more) round the buttons on the right, and a capsule round the chat's
     * name and picture, which Messenger makes one wide button. The name's capsule hugs that button instead of running on
     * under the buttons that moved into the menu, so it no longer shows a long empty end after a name that was cut short.
     * All three are as tall as [PIECE_DP] and sit on one line, the middle of the buttons.
     */
    static List<RectF> topPieces(View bar, float d) {
        List<RectF> pieces = new ArrayList<>();
        int width = bar.getWidth(), height = bar.getHeight();
        if (width <= 0 || height <= 0) return pieces;
        List<RectF> buttons = new ArrayList<>();
        collectButtons(bar, 0f, 0f, buttons, 0);
        RectF back = null, title = null;
        float rightLeft = Float.MAX_VALUE, rightRight = -1f, rightMid = 0f, rightCount = 0f;
        for (RectF button : buttons) {
            if (button.width() > 64 * d || button.height() > 64 * d) {
                // The chat's name and picture: a wide button that is not the whole bar.
                if (button.width() < width * 0.9f && button.centerX() > width * 0.15f && button.centerX() < width * 0.85f
                    && (title == null || button.width() > title.width())) title = button;
                continue;
            }
            if (button.centerX() < width * 0.2f) {
                if (back == null || button.left < back.left) back = button;
            } else if (button.centerX() > width * 0.5f) {
                rightLeft = Math.min(rightLeft, button.left);
                rightRight = Math.max(rightRight, button.right);
                rightMid += button.centerY();
                rightCount++;
            }
        }
        float size = Math.min(PIECE_DP * d, height - 4 * d);
        float mid = back != null ? back.centerY() : rightCount > 0 ? rightMid / rightCount : height / 2f;
        mid = Math.max(size / 2f, Math.min(height - size / 2f, mid));
        float backRight = 8 * d, actionsLeft = width - 8 * d;
        if (back != null) {
            RectF circle = new RectF(back.centerX() - size / 2f, mid - size / 2f, back.centerX() + size / 2f, mid + size / 2f);
            pieces.add(circle);
            backRight = circle.right;
        }
        if (rightRight > 0f) {
            RectF actions;
            if (rightRight - rightLeft <= 64 * d) {
                float centre = (rightLeft + rightRight) / 2f;
                actions = new RectF(centre - size / 2f, mid - size / 2f, centre + size / 2f, mid + size / 2f);
            } else {
                actions = new RectF(Math.max(4 * d, rightLeft - 4 * d), mid - size / 2f,
                    Math.min(width - 4 * d, rightRight + 4 * d), mid + size / 2f);
            }
            pieces.add(actions);
            actionsLeft = actions.left;
        }
        float nameLeft = backRight + 6 * d, nameRight = actionsLeft - 6 * d;
        if (title != null) {
            nameLeft = Math.max(nameLeft, title.left - 4 * d);
            nameRight = Math.min(nameRight, title.right + 10 * d);
        }
        RectF name = new RectF(nameLeft, mid - size / 2f, nameRight, mid + size / 2f);
        if (name.width() > 60 * d && (back != null || rightRight > 0f)) pieces.add(name);
        return pieces;
    }

    /** Every clickable, showing view below [group], as a rectangle in the top bar's coordinates. Stops at the first one down each branch. */
    private static void collectButtons(View group, float x, float y, List<RectF> out, int depth) {
        if (!(group instanceof ViewGroup) || depth > 6 || out.size() > 40) return;
        ViewGroup parent = (ViewGroup) group;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() <= 0 || child.getHeight() <= 0) continue;
            float left = x + child.getLeft() + child.getTranslationX();
            float top = y + child.getTop() + child.getTranslationY();
            if (child.isClickable()) out.add(new RectF(left, top, left + child.getWidth(), top + child.getHeight()));
            else collectButtons(child, left, top, out, depth + 1);
        }
    }

    /**
     * The frost over the status bar, or under the message box over the navigation bar when [low]. [from] is the bar's
     * colour it copies, so a new one is noticed. With a [band], it's the background of a whole view around the chat:
     * its own background is drawn as it was and the frost only in the band at the top (or the bottom), and only while
     * the bar shows, since that view holds the chat list's screen too.
     */
    static final class StripFrost extends Frost {
        final Drawable from;
        final int band;
        final boolean low;
        private final WeakReference<View> bar;
        /** Set for the Zhwii look, which fades this strip instead of frosting it. */
        private final WeakReference<View> strip, list;

        StripFrost(Drawable backdrop, Drawable own, Drawable faded, Drawable from, int band, boolean low, View bar,
                   View strip, View list) {
            super(backdrop, own, faded);
            this.from = from;
            this.band = band;
            this.low = low;
            this.bar = new WeakReference<>(bar);
            this.strip = new WeakReference<>(strip);
            this.list = new WeakReference<>(list);
        }

        private void paintGlass(Canvas canvas) {
            View host = strip.get();
            if (host == null) {
                super.draw(canvas);
                return;
            }
            Rect area = new Rect(getBounds());
            if (band > 0) {
                if (low) area.top = Math.max(area.top, area.bottom - band);
                else area.bottom = Math.min(area.bottom, area.top + band);
            }
            fillSlot(canvas, area, host, list.get());
            drawFade(canvas, area, host, list.get(), low);
        }

        @Override protected void onBoundsChange(Rect bounds) {
            if (band <= 0) {
                super.onBoundsChange(bounds);
                return;
            }
            super.onBoundsChange(low
                ? new Rect(bounds.left, Math.max(bounds.top, bounds.bottom - band), bounds.right, bounds.bottom)
                : new Rect(bounds.left, bounds.top, bounds.right, Math.min(bounds.bottom, bounds.top + band)));
        }

        @Override public void draw(Canvas canvas) {
            if (band <= 0) {
                paintGlass(canvas);
                return;
            }
            if (own != null) {
                own.setBounds(getBounds());
                own.draw(canvas);
            }
            View shown = bar.get();
            if (shown != null && shown.isShown()) paintGlass(canvas);
        }
    }

    /** A drawable with no copy to make, drawn see-through as it is. */
    static final class Faded extends Drawable {
        final Drawable own;

        Faded(Drawable own) {
            this.own = own;
        }

        @Override public void draw(Canvas canvas) {
            Rect at = getBounds();
            int saved = canvas.saveLayerAlpha(at.left, at.top, at.right, at.bottom, TINT);
            own.setBounds(at);
            own.draw(canvas);
            canvas.restoreToCount(saved);
        }

        @Override public void setAlpha(int alpha) { }

        @Override public void setColorFilter(android.graphics.ColorFilter filter) { }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Whatever floats over the messages inside the grown view (Messenger's button back to the newest message, a strip
     * along the bottom) moved with it, so a bottom one would now sit under the message box. Each is moved back by
     * what the list grew on its side: the lower half down by the bottom bar, the upper half up by the top bar. Anything
     * that fills its parent grew with it and is left alone. Litho can move one itself, so each frame checks one is
     * still where it was left and moves it from wherever Litho put it.
     */
    private static void ride(Install install) {
        if (install.grown == null || install.grown == install.list) return;
        Set<View> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (View node = install.list; node != install.grown; ) {
            ViewParent parent = node.getParent();
            if (!(parent instanceof ViewGroup)) break;
            ViewGroup group = (ViewGroup) parent;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == node || child == install.top || child == install.bottom) continue;
                float shift = shiftFor(install, group, child);
                if (shift == 0f) continue;
                seen.add(child);
                float[] had = install.riders.get(child);
                if (had != null && had[0] == shift && had[1] == child.getTranslationY()) continue;
                float base = had != null && had[1] == child.getTranslationY() ? child.getTranslationY() - had[0] : child.getTranslationY();
                child.setTranslationY(base + shift);
                install.riders.put(child, new float[] {shift, child.getTranslationY()});
            }
            node = group;
        }
        // One that left the list's views goes back to where it was, since Litho hands its views on to other screens.
        for (Iterator<Map.Entry<View, float[]>> it = install.riders.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<View, float[]> entry = it.next();
            if (seen.contains(entry.getKey())) continue;
            unride(entry.getKey(), entry.getValue());
            it.remove();
        }
    }

    private static float shiftFor(Install install, ViewGroup group, View child) {
        if (group.getHeight() <= 0 || child.getHeight() >= group.getHeight() * TALL) return 0f;
        boolean low = (child.getTop() + child.getBottom()) / 2f > group.getHeight() / 2f;
        return low ? -install.grewBottom : install.grewTop;
    }

    private static void unride(View rider, float[] had) {
        if (rider.getTranslationY() == had[1]) rider.setTranslationY(had[1] - had[0]);
    }

    /** A raised bar would cast a shadow onto the messages under it, and no outline means no shadow. */
    private static void raise(View bar) {
        if (bar == null) return;
        bar.setOutlineProvider(null);
        bar.setZ(bar.getZ() + 1f);
    }

    /** Puts [chat]'s bars and list back exactly as they were, for the ones this control changed. */
    static void restore(View chat) {
        Install had = installs.remove(chat);
        if (had == null) return;
        TelegramCalls.unfold(had.top);
        if (had.wall != null) {
            walls.remove(had.list);
            had.wall.setPivotX(had.wallWas[4]);
            had.wall.setPivotY(had.wallWas[5]);
            had.wall.setScaleX(had.wallWas[0]);
            had.wall.setScaleY(had.wallWas[1]);
            had.wall.setTranslationX(had.wallWas[2]);
            had.wall.setTranslationY(had.wallWas[3]);
            for (Map.Entry<ViewGroup, boolean[]> entry : had.clips.entrySet()) {
                entry.getKey().setClipChildren(entry.getValue()[0]);
                entry.getKey().setClipToPadding(entry.getValue()[1]);
            }
        }
        if (had.paintedRoot != null) had.paintedRoot.setBackground(had.rootBackground);
        for (Map.Entry<View, Drawable> entry : had.cleared.entrySet()) {
            if (entry.getKey().getBackground() == null) entry.getKey().setBackground(entry.getValue());
        }
        for (Map.Entry<View, float[]> entry : had.lifted.entrySet()) {
            entry.getKey().setElevation(entry.getValue()[0]);
            entry.getKey().setTranslationZ(entry.getValue()[1]);
        }
        give(had.top, had.topZ, had.topOutline);
        give(had.bottom, had.bottomZ, had.bottomOutline);
        if (had.strip != null && had.strip.getBackground() instanceof Frost) had.strip.setBackground(((Frost) had.strip.getBackground()).own);
        if (had.below != null && had.below.getBackground() instanceof Frost) had.below.setBackground(((Frost) had.below.getBackground()).own);
        for (Map.Entry<View, float[]> entry : had.riders.entrySet()) unride(entry.getKey(), entry.getValue());
        if (had.margined && had.bottom.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams box = (ViewGroup.MarginLayoutParams) had.bottom.getLayoutParams();
            box.leftMargin = had.boxLeft;
            box.rightMargin = had.boxRight;
            box.bottomMargin = had.boxBottom;
            had.bottom.setLayoutParams(box);
        }
        if (had.grewTop == 0 && had.grewBottom == 0) return;
        had.list.setPadding(had.list.getPaddingLeft(), had.padTop, had.list.getPaddingRight(), had.padBottom);
        if (had.list instanceof ViewGroup) ((ViewGroup) had.list).setClipToPadding(had.clipped);
        ViewGroup.LayoutParams params = had.grown.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        margins.topMargin = had.topMargin;
        margins.bottomMargin = had.bottomMargin;
        had.grown.setLayoutParams(params);
    }

    /** A bar still frosted gets back the colour it had last. One Litho has given its own colour since is already back. */
    private static void give(View bar, Float z, ViewOutlineProvider outline) {
        if (bar == null) return;
        Drawable now = bar.getBackground();
        if (now instanceof Frost) bar.setBackground(((Frost) now).own);
        bar.setOutlineProvider(outline);
        if (z != null) bar.setZ(z);
    }

    /**
     * The messages behind a bar, blurred. Each draw records the list's own drawing into a render node moved into the
     * bar's corner, hands the node the blur and draws it, so the blur is the GPU's work and the messages behind the
     * bar are the ones on screen. The list is no parent of the bar, so nothing draws itself here. The blur goes on the
     * chat's own solid colour, so nothing from behind the chat shows through the bar.
     */
    @TargetApi(Build.VERSION_CODES.S)
    static final class Backdrop extends Drawable {
        private final WeakReference<View> source, holder;
        private final RenderNode node = new RenderNode("zhwii-ios-bar");
        private final float radius;
        /** The bar's own colour when it's solid, for a chat with no solid colour around the list. */
        private final Integer fallback;
        private final Paint base = new Paint();

        Backdrop(View source, View holder, float radius, Integer fallback) {
            this.source = new WeakReference<>(source);
            this.holder = new WeakReference<>(holder);
            this.radius = radius;
            this.fallback = fallback;
        }

        @Override public void draw(Canvas canvas) {
            View list = source.get(), bar = holder.get();
            Rect at = getBounds();
            if (list == null || bar == null || at.isEmpty()) return;
            Integer color = baseColour(list, fallback);
            if (color != null) {
                base.setColor(color);
                canvas.drawRect(at, base);
            }
            if (!(canvas instanceof RecordingCanvas) || list.getWidth() <= 0 || list.getHeight() <= 0) return;
            try {
                node.setPosition(0, 0, at.width(), at.height());
                RecordingCanvas into = node.beginRecording();
                try {
                    int[] mine = new int[2], theirs = new int[2];
                    bar.getLocationOnScreen(mine);
                    list.getLocationOnScreen(theirs);
                    into.translate(-at.left, -at.top);
                    drawWall(into, bar, list);
                    into.translate(theirs[0] - mine[0], theirs[1] - mine[1]);
                    list.draw(into);
                } finally {
                    node.endRecording();
                }
                node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
                canvas.save();
                canvas.translate(at.left, at.top);
                ((RecordingCanvas) canvas).drawRenderNode(node);
                canvas.restore();
            } catch (Throwable error) {
                Settings.hookFailedPrivately(KEY, "Can't blur behind the chat's bar", error);
            }
        }

        @Override public void setAlpha(int alpha) { }

        @Override public void setColorFilter(android.graphics.ColorFilter filter) { }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
}

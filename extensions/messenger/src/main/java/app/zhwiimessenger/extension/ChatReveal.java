package app.zhwiimessenger.extension;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.WeakHashMap;

/**
 * The entrance in the chat-open demo video: once a chat opens, the header's back arrow, picture and name come in one
 * after another, then the messages come in from the oldest shown to the newest, each one out of a blur and a little
 * low and small. It rides on the chat's own hooks (ChatAnimation) but has its own switch, Chat Reveal. It reads the chat only through the View API: the message list is found
 * the way ChatJump finds it, and the header is whatever is drawn above that list. Everything here runs on the main
 * thread, and a view it can't find is left as Messenger drew it.
 */
public final class ChatReveal {
    /** Its own switch, so the entrance works with or without the slide. It needs the chat hooks of Slide chats. */
    public static final String KEY = "chat_reveal";
    /** The speed picked under the switch, in percent of the usual one. It covers the flight and the burst too. */
    static final String SPEED = "chat_reveal_speed";
    static final int SPEED_MIN = 25;
    static final int SPEED_MAX = 500;
    static final int SPEED_STEP = 25;
    static final int SPEED_USUAL = 100;
    static final long REVEAL_MS = 320;
    /** Between one message starting and the next, and between one header item and the next. */
    static final long ROW_STEP_MS = 55;
    static final long HEADER_STEP_MS = 70;
    /** The header goes first; the first message starts this long after the first header item. */
    static final long ROWS_AFTER_MS = 140;
    /** Only the newest messages shown take part, so a full screen of them doesn't take a second to appear. */
    static final int MAX_ROWS = 6;
    static final int MAX_HEADER = 4;
    /** How long a chat that hasn't drawn any message yet is waited for before the entrance is let go. */
    static final long WAIT_MS = 400;
    static final float ROW_DROP_DP = 10f;
    static final float ROW_SCALE = 0.94f;
    static final float HEADER_SCALE = 0.85f;
    static final float BLUR_DP = 6f;
    /** The exit: how long one item takes to go, and the gaps between items going. It is quicker than the entrance. */
    static final long CONCEAL_MS = 220;
    static final long CONCEAL_ROW_STEP_MS = 25;
    static final long CONCEAL_HEADER_STEP_MS = 30;
    /** How long after the exit should have finished a view that is still on screen is put back as it was. */
    static final long CONCEAL_SAFETY_MS = 600;
    /** The header items come in a little soft too, but less than the messages. */
    static final float HEADER_BLUR_DP = 3f;
    /** Header items are only looked for this far down, and nothing thinner than this counts as one. */
    static final float HEADER_REACH_DP = 160f;
    static final float HEADER_MIN_DP = 12f;
    /** Blur is set in steps of this many pixels, so a frame doesn't build a new effect for a change nobody sees. */
    static final float BLUR_STEP_PX = 1f;
    /** The blur is gone by this share of the entrance; the rest is just the rise and fade, which cost nothing. */
    static final float BLUR_END = 0.6f;

    private ChatReveal() {}

    /** The saved speed, kept to the slider's range and steps. Nothing saved means the usual one. */
    static int speed() {
        return Settings.preferences == null ? SPEED_USUAL : cleanSpeed(Settings.preferences.getInt(SPEED, SPEED_USUAL));
    }

    static int cleanSpeed(int percent) {
        int kept = Math.max(SPEED_MIN, Math.min(SPEED_MAX, percent));
        return Math.round(kept / (float) SPEED_STEP) * SPEED_STEP;
    }

    /** How long [ms] of the usual animation takes at the picked speed. */
    static long timed(long ms) {
        return ms * SPEED_USUAL / speed();
    }

    /** Android's Remove animations turns this off too. */
    static boolean on() {
        return ValueAnimator.areAnimatorsEnabled() && Settings.enabled(KEY);
    }

    /** Plays the entrance on [root] the first time it draws with messages in it. Does nothing when the setting is off. */
    static void start(View root) {
        start(root, false);
    }

    /** The messages' entrance alone: the flight's burst has already brought in the header (AvatarFlight). */
    static void startAfterFlight(View root) {
        start(root, true);
    }

    private static void start(View root, boolean rowsOnly) {
        try {
            if (root == null || !on()) return;
            root.getViewTreeObserver().addOnPreDrawListener(new Waiter(root, rowsOnly));
            root.invalidate();
        } catch (RuntimeException error) {
            Settings.hookFailed(KEY, "Can't animate a chat", error);
        }
    }

    /**
     * Waits for the chat's first frame with messages, then sets every view to where the entrance starts before that
     * frame is drawn, so nothing shows at full strength for a moment first.
     */
    static final class Waiter implements ViewTreeObserver.OnPreDrawListener {
        private final View root;
        private long firstLook;

        private final boolean rowsOnly;

        Waiter(View root, boolean rowsOnly) {
            this.root = root;
            this.rowsOnly = rowsOnly;
        }

        @Override public boolean onPreDraw() {
            long now = SystemClock.uptimeMillis();
            if (firstLook == 0) firstLook = now;
            try {
                View list = root.isShown() ? ChatJump.listIn(root) : null;
                List<View> rows = list == null ? Collections.emptyList() : rowsOf(list);
                if (rows.isEmpty() && now - firstLook < WAIT_MS) return true;
                ViewTreeObserver observer = root.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                reveal(root, list, rows, rowsOnly);
            } catch (RuntimeException error) {
                ViewTreeObserver observer = root.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                Settings.hookFailed(KEY, "Can't animate a chat", error);
            }
            return true;
        }
    }

    /** The newest messages shown in [list], oldest first. A row that hasn't been laid out yet is left out. */
    static List<View> rowsOf(View list) {
        List<View> rows = new ArrayList<>();
        if (!(list instanceof ViewGroup)) return rows;
        ViewGroup group = (ViewGroup) list;
        for (int i = 0; i < group.getChildCount(); i++) {
            View row = group.getChildAt(i);
            if (row.getVisibility() == View.VISIBLE && row.getWidth() > 0 && row.getHeight() > 0) rows.add(row);
        }
        Collections.sort(rows, (a, b) -> Integer.compare(a.getTop(), b.getTop()));
        return rows.size() > MAX_ROWS ? new ArrayList<>(rows.subList(rows.size() - MAX_ROWS, rows.size())) : rows;
    }

    /**
     * The views drawn above [list] in [root], leftmost first (rightmost first in a right-to-left language), which in
     * a chat is the back arrow, the picture and the name. A header drawn over the list's top, rather than above it,
     * isn't found, and its chat just goes without that part of the entrance.
     */
    static List<View> headerOf(View root, View list) {
        List<View> found = new ArrayList<>();
        float density = root.getResources().getDisplayMetrics().density;
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        int rootTop = at[1];
        int reach = rootTop + Math.round(HEADER_REACH_DP * density);
        int floor = list == null ? reach : listTop(list);
        int thin = Math.round(HEADER_MIN_DP * density);
        ArrayDeque<View> todo = new ArrayDeque<>();
        todo.add(root);
        while (!todo.isEmpty()) {
            View view = todo.poll();
            if (view == list || !view.isShown()) continue;
            boolean leaf = !(view instanceof ViewGroup) || ((ViewGroup) view).getChildCount() == 0;
            if (leaf && view != root && view.getWidth() > 0 && view.getHeight() >= thin && view.getAlpha() > 0f) {
                view.getLocationOnScreen(at);
                int bottom = at[1] + view.getHeight();
                if (at[1] >= rootTop && bottom <= Math.min(floor, reach)) found.add(view);
            } else if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) todo.add(group.getChildAt(i));
            }
        }
        boolean rtl = ChatAnimation.rightToLeft();
        int[] a = new int[2];
        int[] b = new int[2];
        Collections.sort(found, (x, y) -> {
            x.getLocationOnScreen(a);
            y.getLocationOnScreen(b);
            return rtl ? Integer.compare(b[0], a[0]) : Integer.compare(a[0], b[0]);
        });
        return found.size() > MAX_HEADER ? new ArrayList<>(found.subList(0, MAX_HEADER)) : found;
    }

    private static int listTop(View list) {
        int[] at = new int[2];
        list.getLocationOnScreen(at);
        return at[1];
    }

    static void reveal(View root, View list, List<View> rows) {
        reveal(root, list, rows, false);
    }

    private static void reveal(View root, View list, List<View> rows, boolean rowsOnly) {
        sweepLater(root, list);
        long delay = 0;
        List<View> header = rowsOnly ? Collections.emptyList() : headerOf(root, list);
        for (View item : header) {
            play(item, delay, HEADER_SCALE, 0f, HEADER_BLUR_DP);
            delay += timed(HEADER_STEP_MS);
        }
        delay = header.isEmpty() ? 0 : timed(ROWS_AFTER_MS);
        for (View row : rows) {
            play(row, delay, ROW_SCALE, ROW_DROP_DP, BLUR_DP);
            delay += timed(ROW_STEP_MS);
        }
    }

    /**
     * Last resort for "the messages never showed": once the entrance should be long over, any message in the list that
     * nothing is animating any more but that is still faint or tiny is put back to plain.
     */
    private static void sweepLater(View root, View list) {
        if (!(list instanceof ViewGroup)) return;
        long wait = timed(REVEAL_MS + ROW_STEP_MS * MAX_ROWS + ROWS_AFTER_MS) + CONCEAL_SAFETY_MS;
        root.postDelayed(() -> {
            try {
                ViewGroup group = (ViewGroup) list;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View row = group.getChildAt(i);
                    if (ACTIVE.containsKey(row) || row.getVisibility() != View.VISIBLE || !root.isShown()) continue;
                    if (row.getAlpha() < 0.99f && ChatAnimation.concealingUntil < SystemClock.uptimeMillis()) row.setAlpha(1f);
                    if (row.getScaleX() < 0.99f || row.getScaleY() < 0.99f) { row.setScaleX(1f); row.setScaleY(1f); }
                    if (Build.VERSION.SDK_INT >= 31) row.setRenderEffect(null);
                }
            } catch (RuntimeException ignored) {
            }
        }, wait);
    }

    /**
     * The entrance backwards, for a chat that is closing: the newest messages go first, each one small, low and soft
     * as it fades, then the header's items. Returns how long it all takes [ms], or 0 when there was nothing to move.
     * The views are left hidden when it ends, since the chat is on its way off screen, and put back as they were once
     * the chat's views are detached (or, if the chat didn't close after all, a little later).
     */
    static long conceal(View root) {
        try {
            if (root == null || !on() || !root.isShown()) return 0;
            View list = ChatJump.listIn(root);
            List<View> rows = list == null ? Collections.emptyList() : rowsOf(list);
            List<View> header = headerOf(root, list);
            if (rows.isEmpty() && header.isEmpty()) return 0;
            long delay = 0;
            for (int i = rows.size() - 1; i >= 0; i--) {
                playOut(rows.get(i), delay, ROW_SCALE, ROW_DROP_DP, BLUR_DP);
                delay += timed(CONCEAL_ROW_STEP_MS);
            }
            // The header starts going while the last messages still are.
            long headerAt = rows.isEmpty() ? 0 : delay / 2;
            long end = rows.isEmpty() ? 0 : delay - timed(CONCEAL_ROW_STEP_MS);
            for (int i = header.size() - 1; i >= 0; i--) {
                playOut(header.get(i), headerAt, HEADER_SCALE, 0f, HEADER_BLUR_DP);
                end = Math.max(end, headerAt);
                headerAt += timed(CONCEAL_HEADER_STEP_MS);
            }
            end = Math.max(end, headerAt - timed(CONCEAL_HEADER_STEP_MS));
            return end + timed(CONCEAL_MS);
        } catch (RuntimeException error) {
            Settings.hookFailed(KEY, "Can't animate a chat", error);
            return 0;
        }
    }

    /**
     * What is running on a view right now. A view only ever has one: a second entrance or exit on the same view takes
     * over from the first and keeps the first one's [rest], which is how the view really looked before any of it. Taking
     * the view's look at that moment instead (mid-fade, hidden, a little low) is what used to leave messages faint or
     * invisible for good when two of these overlapped (two entrances, or an exit while the entrance still ran).
     */
    static final class Active {
        final Rest rest;
        final boolean entering;
        ValueAnimator animator;
        View.OnAttachStateChangeListener detach;
        boolean superseded;

        Active(Rest rest, boolean entering) {
            this.rest = rest;
            this.entering = entering;
        }
    }

    /** Main thread only. Weak, so a recycled or dead view doesn't stay here. */
    private static final WeakHashMap<View, Active> ACTIVE = new WeakHashMap<>();

    /** Stops what runs on [view] without putting it back, and returns the look it should finally go back to. */
    private static Rest takeOver(View view) {
        Active old = ACTIVE.remove(view);
        if (old == null) return new Rest(view);
        old.superseded = true;
        if (old.detach != null) view.removeOnAttachStateChangeListener(old.detach);
        if (old.animator != null) old.animator.cancel();
        return old.rest;
    }

    /** Ends what [active] runs on [view] and puts the view back as it was. A no-op once something else took over. */
    private static void settle(View view, Active active) {
        if (ACTIVE.get(view) != active) return;
        ACTIVE.remove(view);
        if (active.detach != null) view.removeOnAttachStateChangeListener(active.detach);
        if (active.animator != null) active.animator.cancel();
        active.rest.restore(view);
    }

    /** Takes [view] from how it is to hidden, small and soft after [delay] ms. */
    static void playOut(View view, long delay, float scale, float dropDp, float blurDp) {
        float density = view.getResources().getDisplayMetrics().density;
        Rest rest = takeOver(view);
        Active active = new Active(rest, false);
        ACTIVE.put(view, active);
        float drop = dropDp * density;
        float blurPx = blurDp > 0f && Build.VERSION.SDK_INT >= 31 ? blurDp * density : 0f;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        active.animator = animator;
        animator.setStartDelay(delay);
        animator.setDuration(timed(CONCEAL_MS));
        animator.setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f));
        float[] lastBlur = {-1f};
        animator.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            float left = 1f - t;
            float size = scale + (1f - scale) * left;
            view.setAlpha(rest.alpha * left);
            view.setScaleX(rest.scaleX * size);
            view.setScaleY(rest.scaleY * size);
            view.setTranslationY(rest.translationY + drop * t);
            if (blurPx > 0f) lastBlur[0] = blur(view, blurPx * t, lastBlur[0]);
        });
        active.detach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { settle(v, active); }
        };
        view.addOnAttachStateChangeListener(active.detach);
        // Still on screen long after the exit: the chat stayed open, so the view goes back as it was.
        view.postDelayed(() -> settle(view, active), delay + timed(CONCEAL_MS) + CONCEAL_SAFETY_MS);
        animator.start();
    }

    /** What a view looked like before the entrance, which is what it goes back to however the entrance ends. */
    static final class Rest {
        final float alpha;
        final float scaleX;
        final float scaleY;
        final float translationY;

        /**
         * A view caught almost invisible or tiny was caught mid-way through something that never finished (Messenger's own
         * animation, or an earlier entrance), and putting it back as it was would leave a message blank for good. Such a
         * look is never a real one for a message or a header item, so it goes back to plain instead.
         */
        Rest(View view) {
            alpha = view.getAlpha() < 0.05f ? 1f : view.getAlpha();
            scaleX = view.getScaleX() < 0.5f ? 1f : view.getScaleX();
            scaleY = view.getScaleY() < 0.5f ? 1f : view.getScaleY();
            translationY = view.getTranslationY();
        }

        void restore(View view) {
            view.setAlpha(alpha);
            view.setScaleX(scaleX);
            view.setScaleY(scaleY);
            view.setTranslationY(translationY);
            if (Build.VERSION.SDK_INT >= 31) view.setRenderEffect(null);
        }
    }

    /** Starts [view] hidden, small and soft, and brings it to how it was after [delay] ms. */
    static void play(View view, long delay, float scale, float dropDp, float blurDp) {
        // Already coming in (two entrances found the same view): the first one carries on.
        Active running = ACTIVE.get(view);
        if (running != null && running.entering) return;
        float density = view.getResources().getDisplayMetrics().density;
        Rest rest = takeOver(view);
        Active active = new Active(rest, true);
        ACTIVE.put(view, active);
        float drop = dropDp * density;
        float blurPx = blurDp > 0f && Build.VERSION.SDK_INT >= 31 ? blurDp * density : 0f;
        // The first frame is drawn before the animator's own first value, so the start is set here.
        begin(view, rest, scale, drop, blurPx);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        active.animator = animator;
        animator.setStartDelay(delay);
        animator.setDuration(timed(REVEAL_MS));
        animator.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        float[] lastBlur = {blurPx};
        animator.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            view.setAlpha(rest.alpha * t);
            view.setScaleX(rest.scaleX * (scale + (1f - scale) * t));
            view.setScaleY(rest.scaleY * (scale + (1f - scale) * t));
            view.setTranslationY(rest.translationY + drop * (1f - t));
            if (blurPx > 0f) lastBlur[0] = blur(view, blurPx * Math.max(0f, 1f - t / BLUR_END), lastBlur[0]);
        });
        active.detach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { settle(v, active); }
        };
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                // Cancelled because something took over: that one owns the view now.
                if (active.superseded) return;
                settle(view, active);
            }
        });
        view.addOnAttachStateChangeListener(active.detach);
        // Whatever stops the animator without ending it (the view's window going away, a frame callback never
        // coming), the view still ends up as it was and never stays faint or hidden.
        view.postDelayed(() -> settle(view, active), delay + timed(REVEAL_MS) + CONCEAL_SAFETY_MS);
        animator.start();
    }

    private static void begin(View view, Rest rest, float scale, float drop, float blurPx) {
        view.setAlpha(0f);
        view.setScaleX(rest.scaleX * scale);
        view.setScaleY(rest.scaleY * scale);
        view.setTranslationY(rest.translationY + drop);
        if (blurPx > 0f) blur(view, blurPx, -1f);
    }

    /** Sets the view's blur and returns what it is now. The effect is only rebuilt when it moved a visible step. */
    static float blur(View view, float radius, float last) {
        if (Build.VERSION.SDK_INT < 31) return 0f;
        if (radius < BLUR_STEP_PX) {
            if (last >= BLUR_STEP_PX || last < 0f) view.setRenderEffect(null);
            return 0f;
        }
        if (Math.abs(radius - last) < BLUR_STEP_PX) return last;
        view.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
        return radius;
    }
}

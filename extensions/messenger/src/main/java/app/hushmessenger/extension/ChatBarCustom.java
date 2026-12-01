package app.hushmessenger.extension;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Telegram-style chat bar. The camera and gallery buttons leave the chat bar, and a paperclip goes just before the
 * microphone in the row of buttons beside the message box. Tapping the paperclip opens the photos straight away, by
 * tapping Messenger's own gallery button. The camera and a "Customize chat bar" row go into the menu the + button
 * opens, through {@link ChatBarPlus}, which already finds that menu. Pressing and holding the paperclip opens the same
 * customizer, a Telegram-style bottom sheet with a switch for each button.
 *
 * Messenger lists the buttons as camera, gallery and microphone, and the names are in the phone's language, so the
 * first one is taken for the camera and the second for the gallery. It rides on the chat fragment hook of
 * {@link ChatBarPlus}, which already sees every chat's view and finds the two bars, so it needs no hook of its own.
 * Hiding is only a visibility change on Messenger's own button, so every state Messenger puts the buttons in keeps
 * working, and switching the control off gives every button back.
 *
 * When "Chat bar buttons in the + menu" is on it owns those buttons already, so this stays out of the way.
 */
public final class ChatBarCustom {
    static final String KEY = "chat_bar_custom";
    /** The names of the buttons you hid, as a string set. */
    static final String HIDDEN = "chat_bar_custom_hidden_v2";
    private static final String TAG = "chat_bar_custom_button";
    private static final int FALLBACK_DP = 40;
    /** Whether the row is laid out like Telegram's (experimental). On unless switched off in the customizer. */
    static final String LAYOUT = "chat_bar_custom_layout";
    /** Telegram's blue. */
    private static final int TELEGRAM_BLUE = 0xFF3390EC;

    /** Buttons this control hid, so only those are given back and Messenger's own hidden ones stay hidden. */
    private static final Map<View, Boolean> hiding = new WeakHashMap<>();
    /** Every named button seen in a bar, with its name, so a hidden one still has a row to bring it back. */
    private static final Map<View, String> known = new WeakHashMap<>();
    /** What each button drew while it was still shown, for its row in the sheet. */
    private static final Map<View, Bitmap> icons = new WeakHashMap<>();

    /** The children of each group this control reordered, in Messenger's own order, so they can be put back. */
    private static final Map<ViewGroup, List<View>> original = new WeakHashMap<>();

    private ChatBarCustom() { }

    /** Called from {@link ChatBarPlus} on every layout of a chat. Never throws. */
    static void look(View root) {
        try {
            // Every layout of the chat asks, so a bar that wasn't there is looked for again only every two seconds.
            long now = android.os.SystemClock.uptimeMillis();
            Long missed = barMiss.get(root);
            ViewGroup bar = missed != null && now - missed < 2000 ? null : ChatBarPlus.named(root, ChatBarPlus.BAR);
            if (bar == null && (missed == null || now - missed >= 2000)) barMiss.put(root, now);
            ViewGroup actions = bar == null ? null : ChatBarPlus.actionsBeside(bar);
            if (actions == null) {
                // Messenger 588 draws the bar in Litho, so none of the named views above exist there.
                lithoBar(root, now);
                return;
            }
            barMiss.remove(root);
            if (!active()) {
                giveBack(actions);
                removeButton(actions);
                arrange(bar, actions, false);
                return;
            }
            List<View> buttons = new ArrayList<>();
            ChatBarPlus.buttonsIn(actions, buttons);
            Set<String> hidden = savedHidden();
            if (hidden == null) {
                // First time: the camera and the gallery, the first two buttons in the row, go into the paperclip's sheet.
                hidden = new HashSet<>();
                int taken = 0;
                for (View button : buttons) {
                    String first = InvisibleButtons.nameOf(button);
                    if (first == null) continue;
                    hidden.add(first);
                    if (++taken == 2) break;
                }
                save(hidden);
            }
            for (View button : buttons) {
                String name = InvisibleButtons.nameOf(button);
                // A button with no name couldn't be listed to bring it back, so it stays where it is.
                if (name == null) continue;
                known.put(button, name);
                if (button.getVisibility() == View.VISIBLE && !icons.containsKey(button)) {
                    Bitmap picture = ChatBarPlus.iconOf(button);
                    if (picture != null) icons.put(button, picture);
                }
                if (hidden.contains(name)) {
                    if (button.getVisibility() == View.VISIBLE) {
                        hiding.put(button, true);
                        button.setVisibility(View.GONE);
                    }
                } else if (hiding.remove(button) != null && button.getVisibility() == View.GONE) {
                    button.setVisibility(View.VISIBLE);
                }
            }
            placeButton(root, actions, buttons);
            arrange(bar, actions, layoutWanted());
            Settings.enabled(KEY);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't customize the chat bar", error);
        }
    }

    /** When each chat last had no named bar, so the walk for one isn't repeated on every layout. */
    private static final Map<View, Long> barMiss = new WeakHashMap<>();

    /** What the last full pass on a chat saw, to tell when another one is needed. */
    private static final class Lithos {
        EditText field;
        boolean on, typing;
        int w, h;
        long at, fieldAt;
    }

    private static final Map<View, Lithos> lithos = new WeakHashMap<>();

    /**
     * Messenger 588's bar. Chats lay out many times a second, so the views are only searched again when the message box
     * changed size, its words went empty or filled, the switch moved, or 100 ms have passed. Between those, the cheap part
     * runs: Litho can put an alpha or a visibility back at any layout, so those are set again and the icons follow their
     * buttons. Never throws.
     */
    private static void lithoBar(View root, long now) {
        boolean on = Settings.wouldUse(KEY);
        Lithos s = lithos.get(root);
        if (s == null) {
            s = new Lithos();
            lithos.put(root, s);
        }
        if (s.field == null || !s.field.isAttachedToWindow()) {
            s.field = null;
            if (on && now - s.fieldAt >= 500) {
                s.field = firstEdit(root, null);
                s.fieldAt = now;
            }
        }
        EditText field = s.field;
        boolean typing = field != null && field.length() > 0;
        int w = field == null ? 0 : field.getWidth();
        int h = field == null ? 0 : field.getHeight();
        if (on == s.on && typing == s.typing && w == s.w && h == s.h && now - s.at < 100 && !replaced()) {
            refreshPainted();
            return;
        }
        s.on = on;
        s.typing = typing;
        s.w = w;
        s.h = h;
        s.at = now;
        dropQuickEmoji(root, on, field);
        drawIcons(root, on, field);
        emojiOverSearch(root, on, field);
    }

    /** True when Litho took a view this control holds off the screen, which means it built new ones to look at again. */
    private static boolean replaced() {
        for (View view : painted.keySet()) if (!view.isAttachedToWindow()) return true;
        for (View view : quickHidden.keySet()) if (!view.isAttachedToWindow()) return true;
        for (View view : shiftedViews.keySet()) if (!view.isAttachedToWindow()) return true;
        for (View view : padded.keySet()) if (!view.isAttachedToWindow()) return true;
        for (View view : covered.keySet()) if (!view.isAttachedToWindow()) return true;
        for (View view : micHidden.keySet()) if (!view.isAttachedToWindow()) return true;
        return false;
    }

    /** The cheap part of a layout: what Litho may have put back, set again, and the icons moved onto their buttons. */
    private static void refreshPainted() {
        try {
            for (Map.Entry<View, Painted> entry : painted.entrySet()) {
                View button = entry.getKey();
                if (button.getAlpha() != 0f) button.setAlpha(0f);
                place(entry.getValue());
            }
            for (View mic : micHidden.keySet()) if (mic.getVisibility() != View.INVISIBLE) mic.setVisibility(View.INVISIBLE);
            for (Map.Entry<View, Object[]> cover : covered.entrySet()) {
                if (cover.getKey().getAlpha() != 0f) cover.getKey().setAlpha(0f);
                placeCover(cover.getKey(), cover.getValue());
            }
            for (View quick : quickHidden.keySet()) if (quick.getVisibility() != View.INVISIBLE) quick.setVisibility(View.INVISIBLE);
            for (Map.Entry<View, float[]> shift : shiftedViews.entrySet()) {
                if (shift.getKey().getTranslationX() != shift.getValue()[1]) shift.getKey().setTranslationX(shift.getValue()[1]);
            }
            for (Map.Entry<View, int[]> pad : padded.entrySet()) {
                View view = pad.getKey();
                int want = pad.getValue()[0] + pad.getValue()[1];
                if (view.getPaddingStart() != want) {
                    view.setPaddingRelative(want, view.getPaddingTop(), view.getPaddingEnd(), view.getPaddingBottom());
                }
            }
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't redraw the chat bar icons", error);
        }
    }

    /** Puts [p]'s icon on its button, or one width to the right of the + for the emoji button. Redraws only if it moved. */
    private static void place(Painted p) {
        View anchor = p.anchor;
        int size = dp(anchor, p.icon.kind == BarIcon.SEND || p.icon.kind == BarIcon.MIC ? 36 : 24);
        int cx = (anchor.getLeft() + anchor.getRight()) / 2 + Math.round(anchor.getTranslationX())
            + (p.moved ? anchor.getWidth() : 0);
        int cy = (anchor.getTop() + anchor.getBottom()) / 2 + Math.round(anchor.getTranslationY());
        int l = cx - size / 2, t = cy - size / 2, r = cx + size / 2, b = cy + size / 2;
        android.graphics.Rect now = p.icon.getBounds();
        if (now.left != l || now.top != t || now.right != r || now.bottom != b) {
            p.icon.setBounds(l, t, r, b);
            p.icon.invalidateSelf();
        }
    }

    /**
     * The round quick-emoji button (the chat's emoji, where Like used to be) beside the message box, on 588 where the bar's
     * views have no names to find it by. It is taken for the right-most button level with the message box, past the
     * box's right edge, and only while the box is empty and another button sits to its left (the mic), so it is never
     * the Send button that replaces the mic once there's something to send. It is made invisible, which also stops its tap,
     * again on every layout since Litho puts its own state back. Switching the control off gives it back. Never throws.
     */
    private static void dropQuickEmoji(View root, boolean on, EditText field) {
        try {
            for (View old : new ArrayList<>(quickHidden.keySet())) {
                Integer was = quickHidden.get(old);
                if (!on || was == null || !isTheQuickEmoji(field, old)) {
                    quickHidden.remove(old);
                    if (was != null && old.getVisibility() == View.INVISIBLE) old.setVisibility(was);
                }
            }
            if (!on) {
                releaseClips();
                return;
            }
            if (field == null || field.getWidth() <= 0 || field.length() > 0) {
                releaseClips();
                return;
            }
            View found = quickEmojiBeside(root, field);
            if (found == null) {
                releaseClips();
                return;
            }
            if (!quickHidden.containsKey(found)) quickHidden.put(found, found.getVisibility());
            if (found.getVisibility() != View.INVISIBLE) found.setVisibility(View.INVISIBLE);
            // Its round background is Litho's own drawing in a layer the button's visibility doesn't reach, so cut it out too.
            cutCircle(found, field);
            widenBar(found, field);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't remove the quick emoji button", error);
        }
    }

    /** An icon this control drew over a button: the button's own alpha, the view that holds the drawing and the drawing. */
    private static final class Painted {
        final float alpha;
        final ViewGroup holder;
        final BarIcon icon;
        /** The button whose place the icon follows, and whether it sits one width to the right of it. */
        View anchor;
        boolean moved;

        Painted(float alpha, ViewGroup holder, BarIcon icon, View anchor, boolean moved) {
            this.alpha = alpha;
            this.holder = holder;
            this.icon = icon;
            this.anchor = anchor;
            this.moved = moved;
        }
    }

    private static final Map<View, Painted> painted = new WeakHashMap<>();

    /**
     * Telegram's order with Messenger's own icons (nothing is redrawn): the message box moves to just after the +, the
     * buttons that stood between the + and the box (gallery, mic) move to the end of the bar, and the little emoji button
     * that sits inside the box moves to the box's left edge, with the box's words starting after it. Everything is only a
     * translation or a start padding, worked out from each view's place without its own translation so it settles after
     * one pass, and all of it is undone when the control is off, while typing, or when the row isn't recognised. Never throws.
     */
    private static void drawIcons(View root, boolean on, EditText known) {
        try {
            releasePainted();
            ungray();
            EditText field = on ? known : null;
            if (field == null || field.getWidth() <= 0 || field.length() > 0 || !layoutWanted()) {
                unshiftBar();
                return;
            }
            int[] at = new int[2];
            field.getLocationOnScreen(at);
            int fl = at[0] - Math.round(field.getTranslationX());
            int fr = fl + field.getWidth();
            List<View> level = new ArrayList<>();
            collectSmall(root, at[1], at[1] + field.getHeight(), dp(root, 64), level);
            List<View> before = new ArrayList<>();
            View smiley = null;
            int smileyLeft = 0;
            int[] where = new int[2];
            for (View view : level) {
                view.getLocationOnScreen(where);
                int left = where[0] - Math.round(view.getTranslationX());
                int centre = left + view.getWidth() / 2;
                if (centre < fl) before.add(view);
                else if (centre <= fr && (smiley == null || left > smileyLeft)) {
                    smiley = view;
                    smileyLeft = left;
                }
            }
            if (before.size() < 2 || smiley == null) {
                unshiftBar();
                return;
            }
            java.util.Collections.sort(before, (a, b) -> Integer.compare(baseLeft(a), baseLeft(b)));
            List<View> group = before.subList(1, before.size());
            int groupLeft = baseLeft(group.get(0));
            View last = group.get(group.size() - 1);
            int groupRight = baseLeft(last) + last.getWidth();
            int inset = dp(field, 6);
            slide(field, groupLeft - fl);
            for (View button : group) slide(button, fr - groupRight);
            slide(smiley, groupLeft + inset - smileyLeft);
            padStart(field, smiley.getWidth() + inset);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't redraw the chat bar icons", error);
        }
    }

    /** A view's left edge on the screen without its own translation. */
    private static int baseLeft(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return at[0] - Math.round(view.getTranslationX());
    }

    /** Takes off any icon an earlier version of this control drew over Messenger's own. */
    private static void releasePainted() {
        for (View old : new ArrayList<>(painted.keySet())) {
            Painted was = painted.remove(old);
            if (was != null) {
                was.holder.getOverlay().remove(was.icon);
                if (old.getAlpha() == 0f) old.setAlpha(was.alpha);
            }
            Boolean clickable = clickRestore.remove(old);
            if (clickable != null) old.setClickable(clickable);
        }
    }

    /** What the emoji button drew while the box was empty, to stand in for the search icon Messenger swaps in while you type. */
    private static Bitmap emojiPicture;
    /** Search buttons covered with the emoji picture: the view holding the picture, the picture and the button's own alpha. */
    private static final Map<View, Object[]> covered = new WeakHashMap<>();

    /**
     * While you type, Messenger turns the emoji button inside the bar into a search icon. This keeps the emoji drawing
     * there instead: the button is the third from the right in the row of four (+, emoji or search, gallery, mic or Send),
     * its drawing is remembered while the box is empty, and while there are words it is drawn over the search icon, which is
     * made see-through. The button still answers a tap. Any other row shape does nothing. Never throws.
     */
    private static void emojiOverSearch(View root, boolean on, EditText field) {
        try {
            if (!on || field == null || field.getWidth() <= 0) {
                uncover();
                releaseMic();
                return;
            }
            boolean typing = field.length() > 0;
            if (!typing) releaseMic();
            int[] at = new int[2];
            field.getLocationOnScreen(at);
            List<View> level = new ArrayList<>();
            collectSmall(root, at[1], at[1] + field.getHeight() + (typing ? dp(root, 80) : 0), dp(root, 64), level);
            java.util.Collections.sort(level, (a, b) -> Integer.compare(baseLeft(a), baseLeft(b)));
            // Opening the emoji panel while you type brings the mic back beside Send: +, search, gallery, mic, Send. Hide it.
            if (typing && level.size() == 5) {
                hideMic(level.get(3));
                level.remove(3);
            }
            if (level.size() != 4) {
                uncover();
                return;
            }
            View button = level.get(1);
            if (!typing) {
                uncover();
                Bitmap picture = ChatBarPlus.iconOf(button);
                if (picture != null) emojiPicture = picture;
                return;
            }
            if (emojiPicture == null || !(button.getParent() instanceof ViewGroup)) {
                uncover();
                return;
            }
            if (!covered.containsKey(button)) {
                uncover();
                ViewGroup holder = (ViewGroup) button.getParent();
                android.graphics.drawable.BitmapDrawable picture =
                    new android.graphics.drawable.BitmapDrawable(root.getResources(), emojiPicture);
                Object[] cover = new Object[] {holder, picture, button.getAlpha()};
                covered.put(button, cover);
                holder.getOverlay().add(picture);
            }
            Object[] cover = covered.get(button);
            if (button.getAlpha() != 0f) button.setAlpha(0f);
            placeCover(button, cover);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't keep the emoji button's drawing", error);
        }
    }

    /** Mic buttons this control made invisible while there are words, with the visibility each had. */
    private static final Map<View, Integer> micHidden = new WeakHashMap<>();

    private static void hideMic(View mic) {
        if (!micHidden.containsKey(mic)) micHidden.put(mic, mic.getVisibility());
        if (mic.getVisibility() != View.INVISIBLE) mic.setVisibility(View.INVISIBLE);
    }

    private static void releaseMic() {
        for (View mic : new ArrayList<>(micHidden.keySet())) {
            Integer was = micHidden.remove(mic);
            if (was != null && mic.getVisibility() == View.INVISIBLE) mic.setVisibility(was);
        }
    }

    /** Centres the picture on its button. */
    private static void placeCover(View button, Object[] cover) {
        android.graphics.drawable.Drawable picture = (android.graphics.drawable.Drawable) cover[1];
        int w = picture.getIntrinsicWidth(), h = picture.getIntrinsicHeight();
        int cx = (button.getLeft() + button.getRight()) / 2 + Math.round(button.getTranslationX());
        int cy = (button.getTop() + button.getBottom()) / 2 + Math.round(button.getTranslationY());
        android.graphics.Rect now = picture.getBounds();
        if (now.left != cx - w / 2 || now.top != cy - h / 2 || now.right != cx - w / 2 + w || now.bottom != cy - h / 2 + h) {
            picture.setBounds(cx - w / 2, cy - h / 2, cx - w / 2 + w, cy - h / 2 + h);
            picture.invalidateSelf();
        }
    }

    private static void uncover() {
        for (View button : new ArrayList<>(covered.keySet())) {
            Object[] cover = covered.remove(button);
            if (cover == null) continue;
            ((ViewGroup) cover[0]).getOverlay().remove((android.graphics.drawable.Drawable) cover[1]);
            if (button.getAlpha() == 0f) button.setAlpha((Float) cover[2]);
        }
    }

    private static final Map<View, Boolean> clickRestore = new WeakHashMap<>();
    /** Views this control slid sideways: the translation each had and the one it was given. */
    private static final Map<View, float[]> shiftedViews = new WeakHashMap<>();
    /** The buttons of the typing row this control drew in grey. */
    private static final Map<View, Boolean> grayed = new WeakHashMap<>();
    private static Paint grayPaint;

    /**
     * Telegram's look: the emoji button sits inside the message box at its left edge, and the box's own text starts after
     * it. The emoji button is only translated (so it keeps answering a tap where it now is) and the box only gets more
     * padding at its start (so its words are never under the button). Both are put back by {@link #unshiftBar()}.
     */
    private static void shiftBar(View emoji, View plus, EditText field) {
        int[] fieldAt = new int[2];
        int[] emojiAt = new int[2];
        field.getLocationOnScreen(fieldAt);
        emoji.getLocationOnScreen(emojiAt);
        int inset = dp(field, 6);
        slide(emoji, emoji.getTranslationX() + (fieldAt[0] + inset - emojiAt[0]));
        padStart(field, emoji.getWidth() + inset);
    }

    /** Views this control gave extra padding at their start: the padding they had and the extra. */
    private static final Map<View, int[]> padded = new WeakHashMap<>();

    private static void padStart(EditText field, int extra) {
        int[] had = padded.get(field);
        if (had == null) {
            had = new int[] {field.getPaddingStart(), extra};
            padded.put(field, had);
        }
        had[1] = extra;
        int want = had[0] + extra;
        if (field.getPaddingStart() != want) {
            field.setPaddingRelative(want, field.getPaddingTop(), field.getPaddingEnd(), field.getPaddingBottom());
        }
    }

    private static void slide(View view, float to) {
        float[] had = shiftedViews.get(view);
        if (had == null) {
            had = new float[] {view.getTranslationX(), to};
            shiftedViews.put(view, had);
        }
        had[1] = to;
        if (Math.abs(view.getTranslationX() - to) > 0.5f) view.setTranslationX(to);
    }

    private static void unshiftBar() {
        for (View view : new ArrayList<>(shiftedViews.keySet())) {
            float[] had = shiftedViews.remove(view);
            if (had != null) view.setTranslationX(had[0]);
        }
        for (View view : new ArrayList<>(padded.keySet())) {
            int[] had = padded.remove(view);
            if (had != null && view.getPaddingStart() != had[0]) {
                view.setPaddingRelative(had[0], view.getPaddingTop(), view.getPaddingEnd(), view.getPaddingBottom());
            }
        }
    }

    /** The buttons between the + and Send, in the same grey as the icons drawn here, so the row doesn't mix two looks. */
    private static void grayMiddle(List<View> level) {
        if (grayPaint == null) {
            android.graphics.ColorMatrix matrix = new android.graphics.ColorMatrix();
            matrix.setSaturation(0f);
            grayPaint = new Paint();
            grayPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(matrix));
        }
        for (int i = 1; i < level.size() - 1; i++) {
            View view = level.get(i);
            if (grayed.put(view, true) == null) view.setLayerType(View.LAYER_TYPE_HARDWARE, grayPaint);
        }
    }

    private static void ungray() {
        for (View view : new ArrayList<>(grayed.keySet())) {
            grayed.remove(view);
            view.setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }

    /** Clickable views no bigger than [max] and about square, level with the message box, other than ones removed. */
    private static void collectSmall(View view, int top, int bottom, int max, List<View> into) {
        if (view.getVisibility() != View.VISIBLE || ChatJump.isList(view.getClass())) return;
        if (view.isClickable() && !(view instanceof EditText) && !quickHidden.containsKey(view)) {
            int w = view.getWidth(), h = view.getHeight();
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            int middle = at[1] + h / 2;
            if (w > 0 && h > 0 && w <= max && h <= max && Math.abs(w - h) * 2 <= Math.max(w, h)
                && middle >= top && middle <= bottom) {
                into.add(view);
                return; // Nothing inside a button is another button.
            }
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) collectSmall(group.getChildAt(i), top, bottom, max, into);
    }

    /** The bar's view this control cut the quick-emoji button's round background out of, with the clip it had before. */
    private static final Map<View, android.graphics.Rect> clipped = new WeakHashMap<>();

    /**
     * The round background behind the quick-emoji button is drawn by Litho in a layer the button's own visibility doesn't
     * reach, so the bar's view that holds it (the highest one still about as tall as the bar) is clipped to end where the
     * button begins. Only drawing is cut, so nothing else in the bar moves. Never throws.
     */
    private static void cutCircle(View button, EditText field) {
        View bar = button;
        while (bar.getParent() instanceof View) {
            View up = (View) bar.getParent();
            if (up.getHeight() > field.getHeight() * 3 || up.getWidth() <= 0) break;
            bar = up;
        }
        int[] barAt = new int[2];
        int[] buttonAt = new int[2];
        bar.getLocationOnScreen(barAt);
        button.getLocationOnScreen(buttonAt);
        int edge = buttonAt[0] - barAt[0] - dp(bar, 2);
        if (edge <= 0 || bar.getHeight() <= 0) return;
        if (!clipped.containsKey(bar)) clipped.put(bar, bar.getClipBounds());
        bar.setClipBounds(new android.graphics.Rect(0, 0, edge, bar.getHeight()));
    }

    private static void releaseClips() {
        for (View bar : new ArrayList<>(clipped.keySet())) {
            bar.setClipBounds(clipped.remove(bar));
        }
        releaseWidth();
    }

    /** Bars this control made wider than the screen: the width, right margin and kind of change each had. */
    private static final Map<View, int[]> widened = new WeakHashMap<>();

    /**
     * Gives the quick-emoji button's space to the message box. Litho lays the bar out again at whatever width its view
     * gets, and the box takes all the room the buttons leave, so the bar's view is made wider than the screen by the hidden
     * button's width and the gap before it. The box then ends where the button ended and the button itself falls off the
     * screen, which is how the bar looks while you type. Only done while the box is empty, and undone with the clip. Never throws.
     */
    private static void widenBar(View button, EditText field) {
        View bar = button;
        while (bar.getParent() instanceof View) {
            View up = (View) bar.getParent();
            if (up.getHeight() > field.getHeight() * 3 || up.getWidth() <= 0) break;
            bar = up;
        }
        if (widened.containsKey(bar) || !(bar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) bar.getLayoutParams();
        int extra = button.getWidth() + dp(bar, 12);
        if (extra <= 0) return;
        if (lp.width == ViewGroup.LayoutParams.MATCH_PARENT) {
            widened.put(bar, new int[] {lp.width, lp.rightMargin, 0});
            lp.rightMargin -= extra;
        } else if (lp.width > 0) {
            widened.put(bar, new int[] {lp.width, lp.rightMargin, 1});
            lp.width += extra;
        } else {
            return;
        }
        bar.setLayoutParams(lp);
    }

    private static void releaseWidth() {
        for (View bar : new ArrayList<>(widened.keySet())) {
            int[] had = widened.remove(bar);
            if (had == null || !(bar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) continue;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) bar.getLayoutParams();
            lp.width = had[0];
            lp.rightMargin = had[1];
            bar.setLayoutParams(lp);
        }
    }

    /** Buttons this control made invisible, with the visibility each had. */
    private static final Map<View, Integer> quickHidden = new WeakHashMap<>();

    private static boolean isTheQuickEmoji(EditText field, View view) {
        return field != null && field.length() == 0 && view.isAttachedToWindow();
    }

    /** The right-most clickable view level with [field] and past its right edge, when another one stands left of it. */
    private static View quickEmojiBeside(View root, EditText field) {
        int[] at = new int[2];
        field.getLocationOnScreen(at);
        int top = at[1];
        int bottom = at[1] + field.getHeight();
        int right = at[0] + field.getWidth();
        List<View> level = new ArrayList<>();
        collectClickable(root, top, bottom, right, level);
        View best = null;
        int bestRight = Integer.MIN_VALUE;
        int others = 0;
        int[] where = new int[2];
        for (View view : level) {
            view.getLocationOnScreen(where);
            int edge = where[0] + view.getWidth();
            if (edge > bestRight) {
                if (best != null) others++;
                best = view;
                bestRight = edge;
            } else {
                others++;
            }
        }
        if (best == null || others < 1) return null;
        // Round, like the button is: about as wide as it is tall.
        int w = best.getWidth(), h = best.getHeight();
        return Math.abs(w - h) * 4 <= Math.max(w, h) ? best : null;
    }

    private static void collectClickable(View view, int top, int bottom, int right, List<View> into) {
        if (view.getVisibility() == View.GONE || ChatJump.isList(view.getClass())) return;
        if (view.isClickable() && view.getWidth() > 0 && view.getHeight() > 0 && !(view instanceof EditText)) {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            int middle = at[1] + view.getHeight() / 2;
            if (middle >= top && middle <= bottom && at[0] + view.getWidth() / 2 > right - view.getWidth()
                && (view.getVisibility() == View.VISIBLE || quickHidden.containsKey(view))) {
                into.add(view);
            }
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) collectClickable(group.getChildAt(i), top, bottom, right, into);
    }

    static boolean layoutWanted() {
        SharedPreferences prefs = Settings.preferences;
        return prefs == null || prefs.getBoolean(LAYOUT, true);
    }

    /**
     * Telegram's order, tried without being able to see Messenger's views: the message box first, then the paperclip and
     * the microphone after it, and the emoji button at the start inside the box. Nothing moves unless the row is a plain
     * horizontal one holding an EditText, and a button is only taken for the emoji button when it's a clickable sibling of
     * the EditText after it. With [on] false everything goes back where Messenger had it. Never throws.
     */
    private static void arrange(ViewGroup bar, ViewGroup actions, boolean on) {
        try {
            if (!(bar.getParent() instanceof ViewGroup)) return;
            ViewGroup row = (ViewGroup) bar.getParent();
            if (!on) {
                restore(row);
                return;
            }
            if (!(row instanceof LinearLayout)) return;
            View actionsBox = directChild(row, actions);
            EditText field = firstEdit(row, actions);
            View fieldBox = field == null ? null : directChild(row, field);
            if (actionsBox == null || fieldBox == null || actionsBox == fieldBox || directChild(row, bar) == fieldBox) return;
            remember(row);
            int fieldAt = row.indexOfChild(fieldBox);
            int actionsAt = row.indexOfChild(actionsBox);
            if (actionsAt < fieldAt) {
                row.removeView(actionsBox);
                row.addView(actionsBox, row.indexOfChild(fieldBox) + 1);
            }
            // The emoji button: a clickable view after the EditText in the EditText's own row.
            if (field.getParent() instanceof LinearLayout) {
                LinearLayout inside = (LinearLayout) field.getParent();
                if (inside.getOrientation() == LinearLayout.HORIZONTAL) {
                    remember(inside);
                    int editAt = inside.indexOfChild(field);
                    View emoji = null;
                    for (int i = editAt + 1; i < inside.getChildCount() && emoji == null; i++) {
                        View candidate = inside.getChildAt(i);
                        if (candidate.isClickable() && candidate.getVisibility() == View.VISIBLE) emoji = candidate;
                    }
                    if (emoji != null) {
                        inside.removeView(emoji);
                        inside.addView(emoji, 0);
                    }
                }
            }
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't lay the chat bar out like Telegram's", error);
        }
    }

    private static void remember(ViewGroup group) {
        if (original.containsKey(group)) return;
        List<View> children = new ArrayList<>();
        for (int i = 0; i < group.getChildCount(); i++) children.add(group.getChildAt(i));
        original.put(group, children);
    }

    /** Puts each group this control reordered back in Messenger's order. */
    private static void restore(ViewGroup row) {
        List<ViewGroup> groups = new ArrayList<>(original.keySet());
        for (ViewGroup group : groups) {
            List<View> children = original.remove(group);
            if (children == null || !group.isAttachedToWindow()) continue;
            for (View child : children) {
                if (child.getParent() != group) continue;
                group.removeView(child);
                group.addView(child);
            }
        }
    }

    /** The child of [row] that holds [view], or null. */
    private static View directChild(ViewGroup row, View view) {
        View step = view;
        while (step != null && step.getParent() != row) {
            if (!(step.getParent() instanceof View)) return null;
            step = (View) step.getParent();
        }
        return step;
    }

    /** The first EditText under [group], skipping the buttons' own bar. */
    private static EditText firstEdit(View group, ViewGroup skip) {
        if (group == skip) return null;
        if (group instanceof EditText) return (EditText) group;
        if (!(group instanceof ViewGroup) || ChatJump.isList(group.getClass())) return null;
        ViewGroup parent = (ViewGroup) group;
        for (int i = 0; i < parent.getChildCount(); i++) {
            EditText found = firstEdit(parent.getChildAt(i), skip);
            if (found != null) return found;
        }
        return null;
    }

    /** On, and not while the + menu has taken the buttons. */
    private static boolean active() {
        return Settings.wouldUse(KEY) && !Settings.wouldUse(ChatBarPlus.KEY);
    }

    /** The names you hid, or null before anything has been saved. */
    private static Set<String> savedHidden() {
        SharedPreferences prefs = Settings.preferences;
        Set<String> saved = prefs == null ? null : prefs.getStringSet(HIDDEN, null);
        return saved == null ? null : new HashSet<>(saved);
    }

    static Set<String> hidden() {
        Set<String> saved = savedHidden();
        return saved == null ? new HashSet<>() : saved;
    }

    private static void giveBack(ViewGroup actions) {
        List<View> buttons = new ArrayList<>();
        ChatBarPlus.buttonsIn(actions, buttons);
        for (View button : buttons) {
            if (hiding.remove(button) != null && button.getVisibility() == View.GONE) button.setVisibility(View.VISIBLE);
        }
    }

    private static void removeButton(ViewGroup actions) {
        View ours = actions.findViewWithTag(TAG);
        if (ours != null && ours.getParent() instanceof ViewGroup) ((ViewGroup) ours.getParent()).removeView(ours);
    }

    /** Puts the paperclip just before the microphone, once, and keeps it there when Messenger adds to the bar. */
    private static void placeButton(View root, ViewGroup actions, List<View> buttons) {
        List<View> named = new ArrayList<>();
        for (View button : buttons) if (InvisibleButtons.nameOf(button) != null) named.add(button);
        // The microphone is the last button in the row. Without one the paperclip goes at the end of the bar.
        View mic = named.size() >= 3 ? named.get(named.size() - 1) : null;
        ViewGroup home = mic != null && mic.getParent() instanceof ViewGroup ? (ViewGroup) mic.getParent() : actions;
        if (!(home instanceof LinearLayout)) return; // Only a plain row can take one more child safely.
        View ours = actions.findViewWithTag(TAG);
        if (ours == null) {
            ImageView button = new ImageView(actions.getContext());
            button.setTag(TAG);
            button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            button.setContentDescription(words(false));
            button.setClickable(true);
            button.setFocusable(true);
            int pad = dp(actions, 8);
            button.setPadding(pad, pad, pad, pad);
            TypedValue ripple = new TypedValue();
            if (actions.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
                && ripple.resourceId != 0) {
                button.setBackgroundResource(ripple.resourceId);
            }
            button.setOnClickListener(tapped -> openPhotos(root, actions));
            button.setOnLongClickListener(held -> { pick(root, actions); return true; });
            InvisibleButtons.own(button, words(false));
            ours = button;
            int size = sizeOf(actions, buttons);
            int at = mic == null ? home.getChildCount() : home.indexOfChild(mic);
            home.addView(button, at, new LinearLayout.LayoutParams(size, size));
        } else if (ours.getParent() != home || (mic != null && home.indexOfChild(ours) != home.indexOfChild(mic) - 1)
            || (mic == null && home.indexOfChild(ours) != home.getChildCount() - 1)) {
            ((ViewGroup) ours.getParent()).removeView(ours);
            home.addView(ours, mic == null ? home.getChildCount() : home.indexOfChild(mic));
        }
        ((ImageView) ours).setImageDrawable(new Clip(colorOf(buttons)));
    }

    /** The named buttons in the row, in order: camera, gallery, microphone. */
    private static List<View> named(ViewGroup actions) {
        List<View> buttons = new ArrayList<>();
        ChatBarPlus.buttonsIn(actions, buttons);
        List<View> named = new ArrayList<>();
        for (View button : buttons) if (InvisibleButtons.nameOf(button) != null) named.add(button);
        return named;
    }

    private static boolean night(Activity activity) {
        return (activity.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** The paperclip's tap: Messenger's gallery button, the second one in the row, whether or not it's hidden. */
    private static void openPhotos(View root, ViewGroup actions) {
        try {
            List<View> named = named(actions);
            if (named.size() < 2) {
                pick(root, actions);
                return;
            }
            View gallery = named.get(1);
            root.post(gallery::performClick);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't open the photos from the paperclip", error);
        }
    }

    /**
     * Rows for the + menu: the camera, once it has left the bar, and the customizer. {@link ChatBarPlus} puts them in the
     * menu + opens. Empty while this control is off or the + menu switch has taken the buttons.
     */
    static List<ChatBarPlus.Moved> menuItems(View root) {
        List<ChatBarPlus.Moved> items = new ArrayList<>();
        try {
            if (!active()) return items;
            ViewGroup bar = ChatBarPlus.named(root, ChatBarPlus.BAR);
            ViewGroup actions = bar == null ? null : ChatBarPlus.actionsBeside(bar);
            if (actions == null) return items;
            List<View> named = named(actions);
            if (!named.isEmpty()) {
                View camera = named.get(0);
                String name = InvisibleButtons.nameOf(camera);
                if (name != null && hidden().contains(name)) {
                    items.add(new ChatBarPlus.Moved(camera, glyph(0), ChatBarPlus.label(name), null));
                }
            }
            boolean vi = Locale.getDefault().getLanguage().equals("vi");
            items.add(new ChatBarPlus.Moved(actions, glyph(2), vi ? "Tùy chỉnh thanh nhập" : "Customize chat bar",
                () -> pick(root, actions)));
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't build the + menu rows", error);
        }
        return items;
    }

    /** A grey icon for a row in the + menu, drawn here so no resource has to be added to Messenger's APK. */
    private static Bitmap glyph(int kind) {
        Bitmap picture = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        Glyph glyph = new Glyph(kind, 0xFF8E8E93);
        glyph.setBounds(6, 6, 90, 90);
        glyph.draw(new Canvas(picture));
        return picture;
    }

    /** Shows [sheet] as a bottom sheet that slides up over a dimmed chat. */
    private static void slideUp(Dialog dialog, LinearLayout sheet) {
        dialog.setContentView(sheet);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.setDimAmount(0.4f);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.setOnShowListener(shownNow -> {
            sheet.setTranslationY(dp(sheet, 400));
            sheet.animate().translationY(0).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
        });
        dialog.show();
    }

    /** Same size as the buttons beside it, or 40 dp when none has been measured yet. */
    private static int sizeOf(View view, List<View> buttons) {
        for (View button : buttons) {
            int side = Math.min(button.getWidth(), button.getHeight());
            if (side > 0) return side;
        }
        return dp(view, FALLBACK_DP);
    }

    /** The colour Messenger draws its buttons in, read off one of them, or Messenger's blue. */
    private static int colorOf(List<View> buttons) {
        for (View button : buttons) {
            if (button.getWidth() <= 0 || button.getHeight() <= 0) continue;
            try {
                Bitmap drawn = Bitmap.createBitmap(button.getWidth(), button.getHeight(), Bitmap.Config.ARGB_8888);
                button.draw(new Canvas(drawn));
                int found = 0;
                for (int y = 0; y < drawn.getHeight() && found == 0; y++) {
                    for (int x = 0; x < drawn.getWidth(); x++) {
                        int pixel = drawn.getPixel(x, y);
                        if (Color.alpha(pixel) > 200) { found = pixel; break; }
                    }
                }
                drawn.recycle();
                if (found != 0) return found | 0xFF000000;
            } catch (RuntimeException | OutOfMemoryError unreadable) {
                // A picture only the GPU can read: try the next button.
            }
        }
        return 0xFF0866FF;
    }

    /** The sheet: one switch per named button, in Telegram's bottom sheet look, applied when Save is tapped. */
    private static void pick(View root, ViewGroup actions) {
        try {
            Activity activity = MenuBlur.activity(root.getContext());
            if (activity == null || activity.isFinishing()) return;
            List<View> buttons = new ArrayList<>();
            ChatBarPlus.buttonsIn(actions, buttons);
            List<String> raw = new ArrayList<>();
            List<View> shown = new ArrayList<>();
            for (View button : buttons) {
                String name = known.containsKey(button) ? known.get(button) : InvisibleButtons.nameOf(button);
                if (name == null || raw.contains(name)) continue;
                raw.add(name);
                shown.add(button);
            }
            if (raw.isEmpty()) return;
            Set<String> hidden = hidden();
            boolean[] on = new boolean[raw.size()];
            boolean vi = Locale.getDefault().getLanguage().equals("vi");
            boolean night = (activity.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int surface = night ? 0xFF212121 : 0xFFFFFFFF;
            int primary = night ? 0xFFFFFFFF : 0xFF000000;
            int secondary = 0xFF8E8E93;
            int divider = night ? 0x1FFFFFFF : 0x14000000;

            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout sheet = new LinearLayout(activity);
            sheet.setOrientation(LinearLayout.VERTICAL);
            sheet.setPadding(0, dp(sheet, 8), 0, dp(sheet, 16));
            GradientDrawable card = new GradientDrawable();
            card.setColor(surface);
            float top = dp(sheet, 16);
            card.setCornerRadii(new float[] {top, top, top, top, 0, 0, 0, 0});
            sheet.setBackground(card);

            View handle = new View(activity);
            GradientDrawable bar = new GradientDrawable();
            bar.setColor(night ? 0x33FFFFFF : 0x22000000);
            bar.setCornerRadius(dp(sheet, 2));
            handle.setBackground(bar);
            LinearLayout.LayoutParams handleSize = new LinearLayout.LayoutParams(dp(sheet, 36), dp(sheet, 4));
            handleSize.gravity = Gravity.CENTER_HORIZONTAL;
            sheet.addView(handle, handleSize);

            TextView title = new TextView(activity);
            title.setText(words(true));
            title.setTextColor(primary);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setPadding(dp(sheet, 20), dp(sheet, 16), dp(sheet, 20), dp(sheet, 2));
            sheet.addView(title);
            TextView hint = new TextView(activity);
            hint.setText(vi ? "Chọn nút hiện trên thanh nhập" : "Choose which buttons show in the chat bar");
            hint.setTextColor(secondary);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            hint.setPadding(dp(sheet, 20), 0, dp(sheet, 20), dp(sheet, 8));
            sheet.addView(hint);

            List<TgSwitch> switches = new ArrayList<>();
            for (int i = 0; i < raw.size(); i++) {
                final int index = i;
                on[i] = !hidden.contains(raw.get(i));
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(sheet, 20), 0, dp(sheet, 20), 0);
                row.setClickable(true);
                TypedValue ripple = new TypedValue();
                if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true) && ripple.resourceId != 0) {
                    row.setBackgroundResource(ripple.resourceId);
                }
                ImageView icon = new ImageView(activity);
                Bitmap picture = icons.get(shown.get(i));
                if (picture != null) {
                    icon.setImageBitmap(picture);
                    icon.setColorFilter(secondary, PorterDuff.Mode.SRC_IN);
                }
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(sheet, 24), dp(sheet, 24));
                iconSize.rightMargin = dp(sheet, 20);
                row.addView(icon, iconSize);
                TextView label = new TextView(activity);
                label.setText(ChatBarPlus.label(raw.get(i)));
                label.setTextColor(primary);
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                TgSwitch toggle = new TgSwitch(activity, on[i], night);
                switches.add(toggle);
                row.addView(toggle, new LinearLayout.LayoutParams(dp(sheet, 40), dp(sheet, 24)));
                row.setOnClickListener(tapped -> {
                    on[index] = !on[index];
                    toggle.set(on[index]);
                });
                sheet.addView(row, new LinearLayout.LayoutParams(-1, dp(sheet, 52)));
            }

            boolean[] layoutOn = {layoutWanted()};
            LinearLayout layoutRow = new LinearLayout(activity);
            layoutRow.setOrientation(LinearLayout.HORIZONTAL);
            layoutRow.setGravity(Gravity.CENTER_VERTICAL);
            layoutRow.setPadding(dp(sheet, 20), 0, dp(sheet, 20), 0);
            layoutRow.setClickable(true);
            LinearLayout words = new LinearLayout(activity);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView layoutTitle = new TextView(activity);
            layoutTitle.setText(vi ? "Bố cục kiểu Telegram" : "Telegram layout");
            layoutTitle.setTextColor(primary);
            layoutTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            words.addView(layoutTitle);
            TextView layoutNote = new TextView(activity);
            layoutNote.setText(vi ? "Thử nghiệm: dời emoji, ghim và micrô" : "Experimental: moves emoji, paperclip and mic");
            layoutNote.setTextColor(secondary);
            layoutNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            words.addView(layoutNote);
            layoutRow.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            TgSwitch layoutToggle = new TgSwitch(activity, layoutOn[0], night);
            layoutRow.addView(layoutToggle, new LinearLayout.LayoutParams(dp(sheet, 40), dp(sheet, 24)));
            layoutRow.setOnClickListener(tapped -> {
                layoutOn[0] = !layoutOn[0];
                layoutToggle.set(layoutOn[0]);
            });
            sheet.addView(layoutRow, new LinearLayout.LayoutParams(-1, dp(sheet, 60)));

            View line = new View(activity);
            line.setBackgroundColor(divider);
            LinearLayout.LayoutParams lineSize = new LinearLayout.LayoutParams(-1, 1);
            lineSize.topMargin = dp(sheet, 8);
            sheet.addView(line, lineSize);

            TextView save = new TextView(activity);
            save.setText(vi ? "Lưu" : "Save");
            save.setTextColor(0xFFFFFFFF);
            save.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            save.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            save.setGravity(Gravity.CENTER);
            GradientDrawable blue = new GradientDrawable();
            blue.setColor(TELEGRAM_BLUE);
            blue.setCornerRadius(dp(sheet, 8));
            save.setBackground(blue);
            save.setOnClickListener(tapped -> {
                Set<String> now = hidden();
                for (int i = 0; i < raw.size(); i++) {
                    if (on[i]) now.remove(raw.get(i)); else now.add(raw.get(i));
                }
                save(now);
                SharedPreferences prefs = Settings.preferences;
                if (prefs != null) prefs.edit().putBoolean(LAYOUT, layoutOn[0]).apply();
                dialog.dismiss();
                look(root);
            });
            LinearLayout.LayoutParams saveSize = new LinearLayout.LayoutParams(-1, dp(sheet, 48));
            saveSize.setMargins(dp(sheet, 16), dp(sheet, 12), dp(sheet, 16), 0);
            sheet.addView(save, saveSize);

            TextView all = new TextView(activity);
            all.setText(vi ? "Hiện tất cả" : "Show all");
            all.setTextColor(TELEGRAM_BLUE);
            all.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            all.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            all.setGravity(Gravity.CENTER);
            all.setOnClickListener(tapped -> {
                save(new HashSet<>());
                dialog.dismiss();
                look(root);
            });
            sheet.addView(all, new LinearLayout.LayoutParams(-1, dp(sheet, 44)));

            slideUp(dialog, sheet);
        } catch (Throwable error) {
            Settings.hookFailedPrivately(KEY, "Can't open the chat bar customizer", error);
        }
    }

    /** Telegram's switch: a thin rounded track with a larger round thumb that slides over. */
    private static final class TgSwitch extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean night;
        private float position;
        private ValueAnimator slide;

        TgSwitch(Context context, boolean checked, boolean night) {
            super(context);
            this.night = night;
            position = checked ? 1f : 0f;
            setClickable(false);
        }

        void set(boolean checked) {
            if (slide != null) slide.cancel();
            slide = ValueAnimator.ofFloat(position, checked ? 1f : 0f).setDuration(160);
            slide.addUpdateListener(animation -> {
                position = (float) animation.getAnimatedValue();
                invalidate();
            });
            slide.start();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float track = h * 0.58f, thumb = h * 0.42f;
            int off = night ? 0xFF4A4A4F : 0xFFC7C7CC;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(blend(off, (TELEGRAM_BLUE & 0x00FFFFFF) | 0x80000000, position));
            canvas.drawRoundRect(0, (h - track) / 2f, w, (h + track) / 2f, track / 2f, track / 2f, paint);
            float cx = thumb + (w - 2 * thumb) * position;
            paint.setColor(blend(night ? 0xFFB0B0B5 : 0xFFFFFFFF, TELEGRAM_BLUE, position));
            canvas.drawCircle(cx, h / 2f, thumb, paint);
        }

        private static int blend(int from, int to, float t) {
            return Color.argb(
                (int) (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t),
                (int) (Color.red(from) + (Color.red(to) - Color.red(from)) * t),
                (int) (Color.green(from) + (Color.green(to) - Color.green(from)) * t),
                (int) (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t));
        }
    }

    private static void save(Set<String> hidden) {
        SharedPreferences prefs = Settings.preferences;
        if (prefs != null) prefs.edit().putStringSet(HIDDEN, hidden).apply();
    }

    private static String words(boolean title) {
        boolean vi = Locale.getDefault().getLanguage().equals("vi");
        if (title) return vi ? "Tùy chỉnh thanh nhập" : "Customize chat bar";
        return vi ? "Đính kèm ảnh. Nhấn giữ để tùy chỉnh." : "Attach photos. Press and hold to customize.";
    }

    private static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    /** Icons for the + menu rows: 0 camera, 1 photo, 2 sliders. */
    private static final class Glyph extends Drawable {
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Glyph(int kind, int color) {
            this.kind = kind;
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public void draw(Canvas canvas) {
            float w = getBounds().width(), h = getBounds().height();
            float x = getBounds().left, y = getBounds().top;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, w / 11f));
            if (kind == 0) {
                canvas.drawRoundRect(x + w * 0.04f, y + h * 0.24f, x + w * 0.96f, y + h * 0.86f, w * 0.14f, w * 0.14f, paint);
                canvas.drawLine(x + w * 0.30f, y + h * 0.24f, x + w * 0.38f, y + h * 0.10f, paint);
                canvas.drawLine(x + w * 0.38f, y + h * 0.10f, x + w * 0.62f, y + h * 0.10f, paint);
                canvas.drawLine(x + w * 0.62f, y + h * 0.10f, x + w * 0.70f, y + h * 0.24f, paint);
                canvas.drawCircle(x + w * 0.5f, y + h * 0.55f, w * 0.18f, paint);
            } else if (kind == 1) {
                canvas.drawRoundRect(x + w * 0.06f, y + h * 0.10f, x + w * 0.94f, y + h * 0.90f, w * 0.14f, w * 0.14f, paint);
                canvas.drawLine(x + w * 0.06f, y + h * 0.74f, x + w * 0.36f, y + h * 0.46f, paint);
                canvas.drawLine(x + w * 0.36f, y + h * 0.46f, x + w * 0.62f, y + h * 0.70f, paint);
                canvas.drawLine(x + w * 0.62f, y + h * 0.70f, x + w * 0.74f, y + h * 0.58f, paint);
                canvas.drawLine(x + w * 0.74f, y + h * 0.58f, x + w * 0.94f, y + h * 0.76f, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(x + w * 0.70f, y + h * 0.30f, w * 0.07f, paint);
            } else {
                float[] ys = {0.22f, 0.50f, 0.78f};
                float[] knobs = {0.68f, 0.32f, 0.58f};
                for (int i = 0; i < 3; i++) {
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawLine(x + w * 0.04f, y + h * ys[i], x + w * 0.96f, y + h * ys[i], paint);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(x + w * knobs[i], y + h * ys[i], w * 0.11f, paint);
                }
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** The chat bar's icons in Telegram's thin line style: +, smile, paperclip, search, mic and the blue Send circle with a paper plane. */
    private static final class BarIcon extends Drawable {
        static final int PLUS = 0, SMILE = 1, CLIP = 2, MIC = 3, SEND = 4, SEARCH = 5;
        final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Clip clip;
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final Path plane = new Path();

        BarIcon(int kind, int color) {
            this.kind = kind;
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            clip = new Clip(color);
        }

        @Override public void draw(Canvas canvas) {
            float w = getBounds().width(), h = getBounds().height();
            float x = getBounds().left, y = getBounds().top;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, w / 12f));
            if (kind == PLUS) {
                canvas.drawLine(x + w * 0.12f, y + h * 0.5f, x + w * 0.88f, y + h * 0.5f, paint);
                canvas.drawLine(x + w * 0.5f, y + h * 0.12f, x + w * 0.5f, y + h * 0.88f, paint);
            } else if (kind == SMILE) {
                canvas.drawCircle(x + w * 0.5f, y + h * 0.5f, w * 0.44f, paint);
                rect.set(x + w * 0.26f, y + h * 0.28f, x + w * 0.74f, y + h * 0.76f);
                canvas.drawArc(rect,
                    20f, 140f, false, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(x + w * 0.37f, y + h * 0.38f, w * 0.045f, paint);
                canvas.drawCircle(x + w * 0.63f, y + h * 0.38f, w * 0.045f, paint);
            } else if (kind == SEARCH) {
                canvas.drawCircle(x + w * 0.44f, y + h * 0.44f, w * 0.32f, paint);
                canvas.drawLine(x + w * 0.67f, y + h * 0.67f, x + w * 0.92f, y + h * 0.92f, paint);
            } else if (kind == CLIP) {
                clip.setBounds(getBounds());
                clip.draw(canvas);
            } else if (kind == MIC) {
                // A round blue button with a white microphone, like the one at the end of Telegram's bar.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(TELEGRAM_BLUE);
                canvas.drawCircle(x + w * 0.5f, y + h * 0.5f, w * 0.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(Color.WHITE);
                paint.setStrokeWidth(Math.max(2f, w / 16f));
                canvas.drawRoundRect(x + w * 0.42f, y + h * 0.25f, x + w * 0.58f, y + h * 0.55f, w * 0.08f, w * 0.08f, paint);
                rect.set(x + w * 0.33f, y + h * 0.40f, x + w * 0.67f, y + h * 0.68f);
                canvas.drawArc(rect, 0f, 180f, false, paint);
                canvas.drawLine(x + w * 0.5f, y + h * 0.68f, x + w * 0.5f, y + h * 0.76f, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(TELEGRAM_BLUE);
                canvas.drawCircle(x + w * 0.5f, y + h * 0.5f, w * 0.5f, paint);
                // A paper plane like Telegram's: a white body with its fold drawn back in the circle's blue.
                plane.reset();
                plane.moveTo(x + w * 0.22f, y + h * 0.48f);
                plane.lineTo(x + w * 0.80f, y + h * 0.22f);
                plane.lineTo(x + w * 0.60f, y + h * 0.78f);
                plane.lineTo(x + w * 0.46f, y + h * 0.57f);
                plane.close();
                paint.setColor(Color.WHITE);
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(Math.max(1f, w / 22f));
                canvas.drawPath(plane, paint);
                paint.setColor(TELEGRAM_BLUE);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawLine(x + w * 0.46f, y + h * 0.57f, x + w * 0.80f, y + h * 0.22f, paint);
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A paperclip, drawn here so no resource has to be added to Messenger's APK. */
    private static final class Clip extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Clip(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public void draw(Canvas canvas) {
            float w = getBounds().width(), h = getBounds().height();
            float x = getBounds().left, y = getBounds().top;
            paint.setStrokeWidth(Math.max(2f, w / 12f));
            path.reset();
            // Slanted like Telegram's: an outer loop, an inner loop and the free end.
            path.moveTo(x + w * 0.70f, y + h * 0.30f);
            path.lineTo(x + w * 0.38f, y + h * 0.62f);
            path.cubicTo(x + w * 0.28f, y + h * 0.72f, x + w * 0.42f, y + h * 0.88f, x + w * 0.54f, y + h * 0.76f);
            path.lineTo(x + w * 0.80f, y + h * 0.50f);
            path.cubicTo(x + w * 0.98f, y + h * 0.32f, x + w * 0.68f, y + h * 0.02f, x + w * 0.48f, y + h * 0.22f);
            path.lineTo(x + w * 0.20f, y + h * 0.50f);
            path.cubicTo(x + w * 0.00f, y + h * 0.70f, x + w * 0.34f, y + h * 1.00f, x + w * 0.56f, y + h * 0.80f);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

package app.zhwiimessenger.extension;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;

/**
 * Animates typing: new letters drop in from above out of a blur, deleted ones drift off and break into fine dust, and a
 * pill-shaped cursor in the theme's colour glides after the text, stretching as it travels. Typing fast builds a combo: a small
 * count like x4 sits just after the cursor, pops on each key, takes brighter colors as it climbs and fades once typing
 * stops. It needs no dex hook. It follows focus on Messenger's own screens and works on any EditText there, except
 * password fields. Chat heads have no activity, so they keep the stock text. Nothing typed is stored or logged.
 * Everything here runs on the main thread.
 */
public final class TextAnimation {
    static final String KEY = "text_animation";
    static final long APPEAR_MS = 260;
    static final long STAGGER_MS = 18;
    /** A long paste finishes starting all its letters within this long. */
    static final long MAX_STAGGER_MS = 350;
    static final long DUST_MS = 700;
    static final int MAX_APPEAR = 80;
    static final int MAX_GHOSTS = 60;
    static final int DUST_PER_GLYPH = 14;
    static final int MAX_DUST = 700;
    /** Used only when the theme's colour can't be read. */
    static final int CURSOR_COLOR = 0xFF0084FF;
    /** The cursor's saved thickness, in half dp (5 is 2.5 dp), and its saved color. No color saved means the theme's accent. */
    static final String WIDTH = "text_animation_width";
    static final String COLOR = "text_animation_color";
    static final int WIDTH_MIN = 1, WIDTH_MAX = 16, WIDTH_DEFAULT = 5;
    /** The cursor's saved brightness in percent: below 100 it fades toward the box, above 100 it turns paler. */
    static final String BRIGHTNESS = "text_animation_brightness";
    static final int BRIGHTNESS_MIN = 20, BRIGHTNESS_MAX = 150, BRIGHTNESS_DEFAULT = 100;
    /** How far above its line a new letter starts, in text sizes, and how soft it is at first, in dp. */
    static final float DROP = 0.6f;
    static final float BLUR_DP = 3f;
    /** Whether the combo shows, on unless turned off. */
    static final String COMBO = "text_animation_combo";
    /** A key within this long of the last one keeps the combo going. */
    static final long COMBO_WINDOW_MS = 1500;
    /** How long the counter takes to fade once the combo is lost. */
    static final long COMBO_FADE_MS = 320;
    /** The count shows from the second key in a row. */
    static final int COMBO_MIN_SHOW = 2;
    /** Where each level of the count starts: its own color, then amber, orange, pink and a shifting rainbow. */
    static final int[] TIERS = {COMBO_MIN_SHOW, 5, 10, 20, 40};

    private static final Map<View, Field> fields = new WeakHashMap<>();
    private static final Map<Activity, ViewTreeObserver.OnGlobalFocusChangeListener> screens = new WeakHashMap<>();

    private TextAnimation() {}

    /** HostScreens hands over Messenger's Application here when the patch applied. */
    public static void register(Application application) {
        application.registerActivityLifecycleCallbacks(new Screens());
    }

    static boolean on() {
        return ValueAnimator.areAnimatorsEnabled() && Settings.enabled(KEY);
    }

    static void focused(View view) {
        try {
            if (!(view instanceof EditText) || password(((EditText) view).getInputType()) || !on()) return;
            Field field = fields.get(view);
            if (field == null) {
                field = new Field((EditText) view);
                fields.put(view, field);
                ((EditText) view).addTextChangedListener(field);
                view.addOnAttachStateChangeListener(field);
            }
            field.start();
        } catch (RuntimeException error) {
            Settings.hookFailed(KEY, "Can't animate a text box", error);
        }
    }

    static boolean password(int type) {
        int kind = type & (InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION);
        return kind == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                || kind == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                || kind == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                || kind == (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
    }

    /**
     * The part that really changed, as {kept at the front, kept at the back}. Keyboards replace the whole word being
     * composed on every key, so without this each key would burst the word and fade it in again.
     */
    static int[] kept(CharSequence old, CharSequence now) {
        int limit = Math.min(old.length(), now.length());
        int front = 0;
        while (front < limit && old.charAt(front) == now.charAt(front)) front++;
        // Never split an emoji's surrogate pair.
        if (front > 0 && Character.isHighSurrogate(old.charAt(front - 1))) front--;
        int back = 0;
        while (back < limit - front && old.charAt(old.length() - 1 - back) == now.charAt(now.length() - 1 - back)) back++;
        if (back > 0 && Character.isLowSurrogate(old.charAt(old.length() - back))) back--;
        return new int[] {front, back};
    }

    static int blend(int from, int to, float share) {
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * share);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * share);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * share);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * share);
        return Color.argb(a, r, g, b);
    }

    static int widthSteps() {
        android.content.SharedPreferences prefs = Settings.preferences;
        int steps = prefs == null ? WIDTH_DEFAULT : prefs.getInt(WIDTH, WIDTH_DEFAULT);
        return Math.max(WIDTH_MIN, Math.min(WIDTH_MAX, steps));
    }

    static int brightness() {
        android.content.SharedPreferences prefs = Settings.preferences;
        int percent = prefs == null ? BRIGHTNESS_DEFAULT : prefs.getInt(BRIGHTNESS, BRIGHTNESS_DEFAULT);
        return Math.max(BRIGHTNESS_MIN, Math.min(BRIGHTNESS_MAX, percent));
    }

    /** The cursor's color at the saved brightness: fainter under 100%, up to 60% toward white at 150%. */
    static int bright(int color) {
        int percent = brightness();
        if (percent == 100) return color;
        if (percent < 100) return withAlpha(color, percent / 100f);
        return blend(color, Color.WHITE, (percent - 100) / 50f * 0.6f);
    }

    /** The color the person picked, or null for the theme's accent. */
    static Integer pickedColor() {
        android.content.SharedPreferences prefs = Settings.preferences;
        return prefs != null && prefs.contains(COLOR) ? prefs.getInt(COLOR, CURSOR_COLOR) : null;
    }

    static int cursorColor(int textColor) {
        Integer picked = pickedColor();
        if (picked != null) return picked;
        return accentColor(textColor);
    }

    /**
     * The cursor takes the app's accent, paler on a dark box so it stands out against light words. Where the accent
     * can't be read it falls back to Messenger's blue.
     */
    static int accentColor(int textColor) {
        try {
            int accent = ChatDialogs.accent();
            int light = (Color.red(textColor) * 299 + Color.green(textColor) * 587 + Color.blue(textColor) * 114) / 1000;
            return light >= 160 ? blend(accent, Color.WHITE, 0.45f) : accent;
        } catch (RuntimeException error) {
            return CURSOR_COLOR;
        }
    }

    static boolean comboOn() {
        android.content.SharedPreferences prefs = Settings.preferences;
        return prefs == null || prefs.getBoolean(COMBO, true);
    }

    /** The combo after one more key: it carries on within the window of the last key and starts again at 1 after it. */
    static int nextCombo(int combo, long lastHit, long now) {
        return combo > 0 && now >= lastHit && now - lastHit <= COMBO_WINDOW_MS ? combo + 1 : 1;
    }

    /** The combo after letters are deleted: one less for each, never below 0. */
    static int shrunk(int combo, int letters) {
        return Math.max(0, combo - Math.max(0, letters));
    }

    /** 0 below the second key in a row, then 1 to 5 as the combo passes 2, 5, 10, 20 and 40. */
    static int tier(int combo) {
        int level = 0;
        for (int i = 0; i < TIERS.length; i++) if (combo >= TIERS[i]) level = i + 1;
        return level;
    }

    /** The color of a level: the cursor's own at the first, then amber, orange, pink and a rainbow that keeps shifting. */
    static int comboColor(int level, int base, long now) {
        switch (level) {
            case 2: return 0xFFFFB300;
            case 3: return 0xFFFF6D00;
            case 4: return 0xFFFF2D75;
            case 5: return Color.HSVToColor(new float[] {(now / 6) % 360, 0.75f, 1f});
            default: return base;
        }
    }

    static int withAlpha(int color, float share) {
        return Color.argb(Math.max(0, Math.min(255, Math.round(Color.alpha(color) * share))), Color.red(color),
                Color.green(color), Color.blue(color));
    }

    static float easeOut(float t) {
        float left = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - left * left * left;
    }

    /** One letter on its way in: it starts above its line, soft and faint, and drops into place. */
    static final class Appear extends CharacterStyle implements UpdateAppearance {
        final long from;
        /** Negative: a positive baseline shift moves text down, so this starts the letter above its line. */
        final float rise;
        final float blur;
        float progress;

        Appear(long from, float rise, float blur) {
            this.from = from;
            this.rise = rise;
            this.blur = blur;
        }

        @Override public void updateDrawState(TextPaint paint) {
            float shown = easeOut(progress);
            int color = paint.getColor();
            paint.setAlpha(Math.round(paint.getAlpha() * (0.15f + 0.85f * shown)));
            paint.baselineShift += Math.round(rise * (1f - shown));
            // A glow of the letter's own colour that closes up as it lands reads as a blur. Older phones skip it.
            if (Build.VERSION.SDK_INT >= 28 && blur > 0f && shown < 1f) {
                paint.setShadowLayer(Math.max(0.1f, blur * (1f - shown)), 0f, 0f,
                        Color.argb(Math.round(Color.alpha(color) * 0.9f * (1f - shown)), Color.red(color),
                                Color.green(color), Color.blue(color)));
            }
        }
    }

    /** A deleted letter fading where it was, in the overlay's coordinates. */
    private static final class Ghost {
        String text;
        float x, baseline, width, top, bottom;
        long born;
    }

    private static final class Dust {
        float x, y, vx, vy, radius;
        long born;
    }

    /** One text box: watches its text, and draws the cursor and the dust over the whole window so nothing clips them. */
    private static final class Field extends Drawable implements TextWatcher, View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener, Choreographer.FrameCallback {
        private final EditText edit;
        private final float density;
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random random = new Random();
        private final List<Ghost> ghosts = new ArrayList<>();
        private final List<Dust> dust = new ArrayList<>();
        private final List<Appear> appearing = new ArrayList<>();
        private final List<Ghost> pending = new ArrayList<>();
        private final TextPaint badgeText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pill = new RectF();
        private final int[] at = new int[2];
        private CharSequence before = "";
        private TextPaint ghostPaint;
        private View root;
        private ViewTreeObserver observer;
        private Drawable stockCursor;
        private boolean ownCursor;
        private boolean running;
        private boolean scheduled;
        private float cursorX, cursorY, cursorHeight, targetX, targetY, targetHeight;
        private boolean cursorPlaced;
        private long movedAt, lastFrame;
        /** The combo: keys in a row, when the last came, when the counter last popped, and when it was lost. */
        private int combo, fadedCombo;
        private long lastHit, popAt, endedAt;
        private boolean popDown;

        Field(EditText edit) {
            this.edit = edit;
            density = edit.getResources().getDisplayMetrics().density;
            badgeText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            badgeText.setTextAlign(Paint.Align.LEFT);
        }

        void start() {
            if (running || !edit.isAttachedToWindow()) return;
            root = edit.getRootView();
            setBounds(0, 0, root.getWidth(), root.getHeight());
            root.getOverlay().add(this);
            observer = edit.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
            running = true;
            cursorPlaced = false;
            // Android 9 can't swap the cursor, so it keeps its own. Hiding it instead would take the drag handle too.
            if (Build.VERSION.SDK_INT >= 29) {
                stockCursor = edit.getTextCursorDrawable();
                GradientDrawable clear = new GradientDrawable();
                clear.setColor(Color.TRANSPARENT);
                clear.setSize(Math.round(2 * density), 0);
                edit.setTextCursorDrawable(clear);
                ownCursor = true;
            }
            schedule(0);
        }

        void stop() {
            if (!running) return;
            running = false;
            Choreographer.getInstance().removeFrameCallback(this);
            scheduled = false;
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            root.getOverlay().remove(this);
            if (ownCursor && Build.VERSION.SDK_INT >= 29) edit.setTextCursorDrawable(stockCursor);
            ownCursor = false;
            Editable text = edit.getText();
            for (Appear span : appearing) text.removeSpan(span);
            appearing.clear();
            ghosts.clear();
            dust.clear();
            pending.clear();
            combo = fadedCombo = 0;
            lastHit = popAt = endedAt = 0;
            popDown = false;
            root = null;
        }

        private void schedule(long delay) {
            if (!running) return;
            if (scheduled) Choreographer.getInstance().removeFrameCallback(this);
            scheduled = true;
            Choreographer.getInstance().postFrameCallbackDelayed(this, delay);
        }

        private boolean animating() {
            return running && edit.isFocused() && edit.isShown() && edit.hasWindowFocus() && edit.getLayout() != null;
        }

        /** Where the text's own coordinates start in the overlay. */
        private float[] origin() {
            edit.getLocationInWindow(at);
            float x = at[0], y = at[1];
            root.getLocationInWindow(at);
            return new float[] {x - at[0] + edit.getTotalPaddingLeft() - edit.getScrollX(),
                    y - at[1] + edit.getTotalPaddingTop() - edit.getScrollY()};
        }

        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            try {
                pending.clear();
                before = s.subSequence(start, start + count).toString();
                if (count == 0 || !animating() || !on()) return;
                Layout layout = edit.getLayout();
                float[] origin = origin();
                ghostPaint = new TextPaint(edit.getPaint());
                ghostPaint.setColor(edit.getCurrentTextColor());
                float low = edit.getScrollY(), high = low + edit.getHeight();
                for (int i = start, next; i < start + count && pending.size() < MAX_GHOSTS; i = next) {
                    next = i + Character.charCount(Character.codePointAt(s, i));
                    if (i >= layout.getText().length()) break;
                    int line = layout.getLineForOffset(i);
                    if (layout.getLineBottom(line) < low || layout.getLineTop(line) > high) continue;
                    Ghost ghost = new Ghost();
                    ghost.text = s.subSequence(i, Math.min(next, s.length())).toString();
                    ghost.width = ghostPaint.measureText(ghost.text);
                    float x = layout.getPrimaryHorizontal(i);
                    if (layout.isRtlCharAt(i)) x -= ghost.width;
                    ghost.x = origin[0] + x;
                    ghost.baseline = origin[1] + layout.getLineBaseline(line);
                    ghost.top = origin[1] + layout.getLineTop(line);
                    ghost.bottom = origin[1] + layout.getLineBottom(line);
                    // Remembers its place in the replaced piece, so letters the keyboard only rewrote can be skipped.
                    ghost.born = i - start;
                    pending.add(ghost);
                }
            } catch (RuntimeException error) {
                pending.clear();
                Settings.hookFailed(KEY, "Can't animate deleted text", error);
            }
        }

        @Override public void onTextChanged(CharSequence s, int start, int removed, int added) {
            try {
                if (!animating() || !on()) return;
                int[] kept = kept(before, s.subSequence(start, start + added));
                long now = SystemClock.uptimeMillis();
                movedAt = now;
                for (Ghost ghost : pending) {
                    long place = ghost.born;
                    if (place < kept[0] || place >= removed - kept[1]) continue;
                    ghost.born = now;
                    ghosts.add(ghost);
                    scatter(ghost, now);
                }
                while (ghosts.size() > MAX_GHOSTS) ghosts.remove(0);
                int from = start + kept[0], to = start + added - kept[1];
                if (to > from && s instanceof Editable) appear((Editable) s, from, to, now);
                // Letters really gone, not just rewritten by the keyboard.
                int gone = removed - kept[0] - kept[1] > 0 ? before.codePointCount(kept[0], removed - kept[1]) : 0;
                if (comboOn()) {
                    if (to > from) hit(now);
                    else if (gone > 0) shrink(now, gone);
                }
                schedule(0);
            } catch (RuntimeException error) {
                Settings.hookFailed(KEY, "Can't animate typed text", error);
            } finally {
                pending.clear();
            }
        }

        @Override public void afterTextChanged(Editable s) {}

        private void appear(Editable text, int from, int to, long now) {
            int letters = Math.min(MAX_APPEAR, Character.codePointCount(text, from, to));
            long step = letters <= 1 ? 0 : Math.min(STAGGER_MS, MAX_STAGGER_MS / (letters - 1));
            int index = 0;
            for (int i = from, next; i < to && index < MAX_APPEAR; i = next, index++) {
                next = Math.min(to, i + Character.charCount(Character.codePointAt(text, i)));
                Appear span = new Appear(now + index * step, -edit.getTextSize() * DROP, BLUR_DP * density);
                appearing.add(span);
                text.setSpan(span, i, next, Editable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        /** One more key: the combo grows and the count pops. */
        private void hit(long now) {
            combo = nextCombo(combo, lastHit, now);
            lastHit = now;
            popAt = now;
            popDown = false;
            endedAt = 0;
        }

        /** Letters deleted: the combo drops by that many, the count squeezes, and the window starts again. */
        private void shrink(long now, int letters) {
            if (combo <= 0) return;
            combo = shrunk(combo, letters);
            lastHit = now;
            popAt = now;
            popDown = true;
            endedAt = 0;
        }

        private void scatter(Ghost ghost, long now) {
            if (ghost.text.trim().isEmpty()) return;
            for (int i = 0; i < DUST_PER_GLYPH && dust.size() < MAX_DUST; i++) {
                Dust grain = new Dust();
                grain.x = ghost.x + random.nextFloat() * ghost.width;
                grain.y = ghost.top + (0.2f + 0.6f * random.nextFloat()) * (ghost.bottom - ghost.top);
                // Speeds are in dp a second: a fine spray that drifts to the right and spreads up and down.
                grain.vx = (random.nextFloat() * 130f - 20f) * density;
                grain.vy = (random.nextFloat() * 110f - 65f) * density;
                grain.radius = (0.35f + 0.65f * random.nextFloat()) * density;
                grain.born = now;
                dust.add(grain);
            }
        }

        @Override public void doFrame(long frameTimeNanos) {
            scheduled = false;
            try {
                if (!running) return;
                if (!edit.isFocused() || !on()) {
                    stop();
                    return;
                }
                long now = SystemClock.uptimeMillis();
                Editable text = edit.getText();
                for (Iterator<Appear> all = appearing.iterator(); all.hasNext();) {
                    Appear span = all.next();
                    int start = text.getSpanStart(span), end = text.getSpanEnd(span);
                    span.progress = (now - span.from) / (float) APPEAR_MS;
                    if (start < 0 || end <= start || span.progress >= 1f) {
                        text.removeSpan(span);
                        all.remove();
                    } else {
                        // Setting it again is what makes the text box redraw this letter.
                        text.setSpan(span, start, end, Editable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
                ghosts.removeIf(ghost -> now - ghost.born >= DUST_MS);
                dust.removeIf(grain -> now - grain.born >= DUST_MS);
                if (combo > 0 && now - lastHit > COMBO_WINDOW_MS) {
                    // Too long since the last key: the counter lets go, fading from the moment the window closed.
                    fadedCombo = combo;
                    endedAt = lastHit + COMBO_WINDOW_MS;
                    combo = 0;
                }
                if (endedAt > 0 && now - endedAt >= COMBO_FADE_MS) endedAt = 0;
                boolean gliding = glide(now);
                invalidateSelf();
                boolean comboing = combo > 0 || endedAt > 0;
                // Idle, it only wakes to blink the cursor.
                schedule(gliding || comboing || !appearing.isEmpty() || !ghosts.isEmpty() || !dust.isEmpty() ? 0 : 250);
            } catch (RuntimeException error) {
                Settings.hookFailed(KEY, "Can't draw the text animation", error);
                stop();
            }
        }

        private boolean glide(long now) {
            float share = 1f - (float) Math.exp(-Math.max(1, Math.min(48, now - lastFrame)) / 60f);
            lastFrame = now;
            cursorX += (targetX - cursorX) * share;
            cursorY += (targetY - cursorY) * share;
            cursorHeight += (targetHeight - cursorHeight) * share;
            boolean moving = Math.abs(targetX - cursorX) > 0.5f || Math.abs(targetY - cursorY) > 0.5f;
            if (!moving) {
                cursorX = targetX;
                cursorY = targetY;
                cursorHeight = targetHeight;
            }
            return moving;
        }

        /** Runs before each draw, so the cursor follows typing, taps, scrolling and the keyboard sliding. */
        @Override public boolean onPreDraw() {
            try {
                if (!running || edit.getLayout() == null) return true;
                if (getBounds().width() != root.getWidth() || getBounds().height() != root.getHeight()) {
                    setBounds(0, 0, root.getWidth(), root.getHeight());
                }
                Layout layout = edit.getLayout();
                int offset = Math.max(0, Math.min(edit.getSelectionEnd(), layout.getText().length()));
                int line = layout.getLineForOffset(offset);
                float[] origin = origin();
                float x = origin[0] + layout.getPrimaryHorizontal(offset);
                // Just the height of the letters, not the whole line with its spacing, so the cursor stays slim.
                float ascent = layout.getPaint().ascent(), descent = layout.getPaint().descent();
                float y = origin[1] + layout.getLineBaseline(line) + ascent;
                float height = (descent - ascent) * 0.9f;
                if (x != targetX || y != targetY || height != targetHeight || !cursorPlaced) {
                    targetX = x;
                    targetY = y;
                    targetHeight = height;
                    movedAt = SystemClock.uptimeMillis();
                    if (!cursorPlaced) {
                        cursorX = x;
                        cursorY = y;
                        cursorHeight = height;
                        cursorPlaced = true;
                    }
                    schedule(0);
                }
            } catch (RuntimeException error) {
                Settings.hookFailed(KEY, "Can't place the cursor", error);
            }
            return true;
        }

        @Override public void draw(Canvas canvas) {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            if (ghostPaint != null) {
                int color = edit.getCurrentTextColor();
                for (Ghost ghost : ghosts) {
                    float t = (now - ghost.born) / (float) DUST_MS;
                    float fade = Math.max(0f, 1f - 1.6f * t);
                    ghostPaint.clearShadowLayer();
                    ghostPaint.setColor(color);
                    ghostPaint.setAlpha(Math.round(Color.alpha(color) * fade));
                    if (Build.VERSION.SDK_INT >= 28 && t > 0f) {
                        ghostPaint.setShadowLayer(Math.max(0.1f, BLUR_DP * density * Math.min(1f, 1.5f * t)), 0f, 0f,
                                Color.argb(Math.round(Color.alpha(color) * fade), Color.red(color),
                                        Color.green(color), Color.blue(color)));
                    }
                    canvas.drawText(ghost.text, ghost.x + 14 * density * easeOut(t),
                            ghost.baseline - 8 * density * easeOut(t), ghostPaint);
                }
                dot.setColor(color);
                for (Dust grain : dust) {
                    float t = Math.min(1f, (now - grain.born) / (float) DUST_MS);
                    float seconds = (now - grain.born) / 1000f;
                    dot.setAlpha(Math.round(Color.alpha(color) * (1f - t)));
                    canvas.drawCircle(grain.x + grain.vx * seconds, grain.y + grain.vy * seconds,
                            grain.radius * (1f - 0.5f * t), dot);
                }
            }
            drawCount(canvas, now);
            if (!ownCursor || !cursorPlaced || !edit.isCursorVisible() || !edit.hasWindowFocus() || !edit.isShown()
                    || edit.getSelectionStart() != edit.getSelectionEnd()) return;
            long still = now - movedAt;
            if (still > 500 && (still / 500) % 2 == 0) return;
            // Hidden once it scrolls out of the box.
            edit.getLocationInWindow(at);
            float top = at[1], bottom = top + edit.getHeight();
            root.getLocationInWindow(at);
            float middle = cursorY + cursorHeight / 2f;
            if (middle < top - at[1] || middle > bottom - at[1]) return;
            // Squashes and stretches like a drop: along the way it is going it gets longer, across it gets thinner.
            float dx = targetX - cursorX, dy = targetY - cursorY;
            float travel = Math.min(1f, (float) Math.hypot(dx, dy) / (28 * density));
            float half = widthSteps() * 0.25f * density;
            float halfWide = half, halfTall = cursorHeight / 2f;
            float centerX = cursorX, centerY = cursorY + halfTall;
            // Only a slight stretch along the way it goes, and never shorter or fatter, so typing and deleting keep the
            // thickness that was picked.
            if (Math.abs(dx) >= Math.abs(dy)) {
                halfWide = half + Math.min(4f * density, 1.5f * half) * travel;
                centerX += dx * 0.15f;
            } else {
                halfTall += 4f * density * travel;
                centerY += dy * 0.15f;
            }
            pill.set(centerX - halfWide, centerY - halfTall, centerX + halfWide, centerY + halfTall);
            dot.setColor(bright(cursorColor(edit.getCurrentTextColor())));
            float round = Math.min(halfWide, halfTall);
            canvas.drawRoundRect(pill, round, round, dot);
        }

        /** The combo as a small count, like x4, just after the cursor on the text's baseline. It grows and brightens with the combo. */
        private void drawCount(Canvas canvas, long now) {
            int shown = combo > 0 ? combo : fadedCombo;
            float fade = combo > 0 ? 1f : endedAt > 0 ? 1f - (now - endedAt) / (float) COMBO_FADE_MS : 0f;
            if (shown < COMBO_MIN_SHOW || fade <= 0f || !cursorPlaced || !edit.hasWindowFocus() || !edit.isShown()) return;
            // Hidden once the cursor scrolls out of the box.
            edit.getLocationInWindow(at);
            float top = at[1], bottom = top + edit.getHeight();
            root.getLocationInWindow(at);
            float middle = cursorY + cursorHeight / 2f;
            if (middle < top - at[1] || middle > bottom - at[1]) return;
            int level = tier(shown);
            int color = comboColor(level, cursorColor(edit.getCurrentTextColor()), now);
            badgeText.setTextSize(edit.getTextSize() * (0.6f + 0.05f * (level - 1)));
            badgeText.setColor(withAlpha(color, (level == 1 ? 0.8f : 0.95f) * fade));
            if (level >= 3 && Build.VERSION.SDK_INT >= 28) badgeText.setShadowLayer(4f * density, 0f, 0f, withAlpha(color, 0.6f * fade));
            else badgeText.clearShadowLayer();
            String label = "x" + shown;
            float width = badgeText.measureText(label);
            float left = Math.min(cursorX + 8f * density, root.getWidth() - width - 6f * density);
            float baseline = cursorY - edit.getPaint().ascent();
            // A little bigger on each key, then it settles. From level 3 it also sways.
            float settle = combo > 0 ? 1f - easeOut(Math.min(1f, (now - popAt) / 180f)) : 0f;
            float pop = popDown ? 1f - 0.3f * settle : 1f + 0.4f * settle;
            float sway = level >= 3 ? (float) Math.sin(now / 120.0) * (level - 2) * 2f : 0f;
            canvas.save();
            canvas.rotate(sway, left, baseline);
            canvas.scale(pop, pop, left, baseline);
            canvas.drawText(label, left, baseline, badgeText);
            canvas.restore();
            badgeText.clearShadowLayer();
        }

        @Override public void onViewAttachedToWindow(View view) {
            if (view.isFocused()) focused(view);
        }

        @Override public void onViewDetachedFromWindow(View view) { stop(); }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class Screens implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity activity) {
            try {
                View decor = activity.getWindow().getDecorView();
                if (!screens.containsKey(activity)) {
                    ViewTreeObserver.OnGlobalFocusChangeListener listener = (old, now) -> {
                        Field left = fields.get(old);
                        if (left != null && old != now) left.stop();
                        focused(now);
                    };
                    decor.getViewTreeObserver().addOnGlobalFocusChangeListener(listener);
                    screens.put(activity, listener);
                }
                focused(decor.findFocus());
            } catch (RuntimeException error) {
                Settings.hookFailed(KEY, "Can't watch for text boxes", error);
            }
        }

        @Override public void onActivityDestroyed(Activity activity) {
            ViewTreeObserver.OnGlobalFocusChangeListener listener = screens.remove(activity);
            if (listener != null) {
                activity.getWindow().getDecorView().getViewTreeObserver().removeOnGlobalFocusChangeListener(listener);
            }
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    }
}

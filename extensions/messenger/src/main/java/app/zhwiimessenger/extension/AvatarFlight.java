package app.zhwiimessenger.extension;

import android.animation.TimeInterpolator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Part of Chat Reveal: tapping a chat in a list lifts its picture off the row, flies it up to where the chat's header
 * shows it, and bursts the chat open from there. The tap's frame is copied before Messenger sees the touch go up. A
 * layer over the window then draws that frame, with a growing round hole that shows the real chat under it. Messenger's
 * views are never moved or hidden, so anything that fails just leaves the chat opening as before.
 */
final class AvatarFlight {
    static final long FLY_MS = 360;
    static final long BURST_MS = 420;
    /** How long the chat takes to fade away on Back, while the picture flies home. */
    static final long LEAVE_MS = 120;
    /** Back at its row, the picture settles with a pop and a ring, this long (before the speed is applied). */
    static final long LAND_MS = 280;
    /** A chat that opens later than this after a tap wasn't opened by it. */
    static final long PICK_MS = 2500;
    /** The most one frame may move the animation on, so a stall while Messenger builds the chat doesn't skip it. */
    static final long MAX_STEP_MS = 24;
    /** Chat rows are about this tall. Story tiles, tabs and messages outside this range are ignored. */
    static final float ROW_MIN_DP = 56f;
    static final float ROW_MAX_DP = 112f;
    /** Where the chat header's picture sits when its view can't be found: x from the start edge, y below the status bar. */
    static final float HEADER_X_DP = 80f;
    static final float HEADER_Y_DP = 32f;
    static final float HEADER_SIZE_DP = 40f;

    private static final Map<Window, Boolean> watched = new WeakHashMap<>();
    private static Pick pick;
    /** The tap behind each chat this flew open, kept so Back can fly the picture home again. */
    private static final Map<Object, Pick> flown = Collections.synchronizedMap(new WeakHashMap<>());

    private AvatarFlight() {}

    /** What a tap on a chat row left behind. Positions are in the window's own pixels. */
    static final class Pick {
        WeakReference<Activity> activity;
        Bitmap screen;
        Bitmap face;
        RectF from;
        /** The picture's corner radius as a share of its size: 0.5 is a circle. */
        float corner;
        long at;
        /** The row's own background where the picture lifted off, read once when the chat opened. */
        int blank;
    }

    /**
     * Puts our window callback on [activity] once. Called as the activity is created, which is before ChatJump can wrap
     * the same window, so ChatJump's wrapper always goes on top of this one and is found there.
     */
    static void watch(Activity activity) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Window window = activity.getWindow();
            Window.Callback current = window == null ? null : window.getCallback();
            if (current == null || watched.put(window, Boolean.TRUE) != null) return;
            window.setCallback((Window.Callback) Proxy.newProxyInstance(AvatarFlight.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class}, new Taps(activity, current)));
        } catch (RuntimeException error) {
            Settings.hookFailed(ChatReveal.KEY, "Can't animate a chat", error);
        }
    }

    private static final class Taps implements InvocationHandler {
        private final WeakReference<Activity> activity;
        private final Window.Callback original;
        private float downX, downY;
        private boolean tap;

        Taps(Activity activity, Window.Callback original) {
            this.activity = new WeakReference<>(activity);
            this.original = original;
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(method.getName())) return args[0] == proxy || original.equals(args[0]);
                if ("hashCode".equals(method.getName())) return original.hashCode();
                return original.toString();
            }
            if ("dispatchTouchEvent".equals(method.getName()) && args != null && args.length == 1
                    && args[0] instanceof MotionEvent) {
                try {
                    follow((MotionEvent) args[0]);
                } catch (RuntimeException error) {
                    Settings.hookFailed(ChatReveal.KEY, "Can't animate a chat", error);
                }
            }
            method.setAccessible(true);
            try {
                return method.invoke(original, args);
            } catch (InvocationTargetException wrapped) {
                throw wrapped.getCause();
            }
        }

        /** Only watches. The touch always goes on to Messenger. */
        private void follow(MotionEvent event) {
            Activity host = activity.get();
            if (host == null) return;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pick = null;
                tap = true;
                downX = event.getX();
                downY = event.getY();
                return;
            }
            float slop = ViewConfiguration.get(host).getScaledTouchSlop();
            if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL
                    || Math.hypot(event.getX() - downX, event.getY() - downY) > slop) {
                tap = false;
            }
            if (action == MotionEvent.ACTION_UP && tap
                    && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()
                    && ChatReveal.on()) {
                capture(host, downX, downY);
            }
        }
    }

    /** Copies the window if (x, y) is on something shaped like a chat row. */
    static void capture(Activity activity, float x, float y) {
        if (Build.VERSION.SDK_INT < 26) return;
        Window window = activity.getWindow();
        View decor = window.peekDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0) return;
        int[] origin = new int[2];
        decor.getLocationInWindow(origin);
        View row = rowUnder(decor, x, y);
        if (row == null) return;
        RectF from = pictureIn(row);
        Bitmap screen = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        long at = SystemClock.uptimeMillis();
        PixelCopy.request(window, screen, result -> {
            if (result != PixelCopy.SUCCESS) return;
            Rect cut = new Rect(Math.round(from.left), Math.round(from.top), Math.round(from.right), Math.round(from.bottom));
            if (!cut.intersect(0, 0, screen.getWidth(), screen.getHeight()) || cut.width() < 2 || cut.height() < 2) return;
            Pick made = new Pick();
            made.activity = new WeakReference<>(activity);
            made.screen = screen;
            made.face = Bitmap.createBitmap(screen, cut.left, cut.top, cut.width(), cut.height());
            made.from = new RectF(cut);
            made.corner = cornerOf(made.face);
            made.at = at;
            pick = made;
        }, new Handler(Looper.getMainLooper()));
    }

    /** The row, in any visible list, under (x, y) that is as wide as the screen and as tall as a chat row. */
    static View rowUnder(View decor, float x, float y) {
        float density = decor.getResources().getDisplayMetrics().density;
        ArrayDeque<View> todo = new ArrayDeque<>();
        todo.add(decor);
        View found = null;
        while (!todo.isEmpty()) {
            View view = todo.poll();
            if (!view.isShown() || !(view instanceof ViewGroup)) continue;
            ViewGroup group = (ViewGroup) view;
            if (ChatJump.isList(view.getClass())) {
                for (int i = group.getChildCount() - 1; i >= 0; i--) {
                    View row = group.getChildAt(i);
                    if (row.getVisibility() == View.VISIBLE && boundsOf(row).contains(x, y)
                            && row.getWidth() >= decor.getWidth() * 0.85f
                            && row.getHeight() >= ROW_MIN_DP * density && row.getHeight() <= ROW_MAX_DP * density) {
                        found = row;
                        break;
                    }
                }
            }
            for (int i = 0; i < group.getChildCount(); i++) todo.add(group.getChildAt(i));
        }
        return found;
    }

    /** The row's picture: a square view near its start edge, or the usual place when the row draws it itself. */
    static RectF pictureIn(View row) {
        float density = row.getResources().getDisplayMetrics().density;
        boolean rtl = ChatAnimation.rightToLeft();
        RectF whole = boundsOf(row);
        ArrayDeque<View> todo = new ArrayDeque<>();
        todo.add(row);
        while (!todo.isEmpty()) {
            View view = todo.poll();
            if (!view.isShown()) continue;
            RectF at = boundsOf(view);
            float inset = rtl ? whole.right - at.right : at.left - whole.left;
            if (squareBetween(view, 44f * density, 76f * density) && inset < 32f * density) return at;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) todo.add(group.getChildAt(i));
            }
        }
        float size = Math.min(56f * density, whole.height() - 8f * density);
        float left = rtl ? whole.right - 16f * density - size : whole.left + 16f * density;
        float top = whole.centerY() - size / 2f;
        return new RectF(left, top, left + size, top + size);
    }

    private static boolean squareBetween(View view, float min, float max) {
        int w = view.getWidth();
        int h = view.getHeight();
        return w >= min && w <= max && Math.abs(w - h) <= w * 0.08f;
    }

    private static RectF boundsOf(View view) {
        int[] at = new int[2];
        view.getLocationInWindow(at);
        return new RectF(at[0], at[1], at[0] + view.getWidth(), at[1] + view.getHeight());
    }

    /**
     * A circle leaves the row's background showing a tenth of the way in from every corner. A rounded square doesn't.
     * This keeps whichever picture shape Messenger or the picture shape control drew.
     */
    static float cornerOf(Bitmap face) {
        int w = face.getWidth() - 1;
        int h = face.getHeight() - 1;
        int dx = Math.round(w * 0.1f);
        int dy = Math.round(h * 0.1f);
        int matches = 0;
        if (near(face.getPixel(0, 0), face.getPixel(dx, dy))) matches++;
        if (near(face.getPixel(w, 0), face.getPixel(w - dx, dy))) matches++;
        if (near(face.getPixel(0, h), face.getPixel(dx, h - dy))) matches++;
        if (near(face.getPixel(w, h), face.getPixel(w - dx, h - dy))) matches++;
        // An online dot covers one corner, so three are enough.
        return matches >= 3 ? 0.5f : 0.22f;
    }

    private static boolean near(int a, int b) {
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255))
            + Math.abs((a & 255) - (b & 255)) < 18;
    }

    /** Starts the flight for [chat] if a tap just asked for one. False leaves the chat to open as before. */
    static boolean start(Object chat) {
        Pick taken = pick;
        pick = null;
        if (taken == null || SystemClock.uptimeMillis() - taken.at > PICK_MS || !ChatReveal.on()) return false;
        Activity activity = taken.activity.get();
        if (activity == null || activity.isFinishing()) return false;
        View decor = activity.getWindow().peekDecorView();
        if (!(decor instanceof ViewGroup) || decor.getWidth() != taken.screen.getWidth()
                || decor.getHeight() != taken.screen.getHeight()) return false;
        Layer layer = new Layer(activity, taken, chat, false);
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // Above anything Messenger raises, the chat it's about to add included.
        layer.setElevation(1000f * decor.getResources().getDisplayMetrics().density);
        layer.setOutlineProvider(null);
        ((ViewGroup) decor).addView(layer, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Removed even if it never gets to draw, so it can't stay over Messenger.
        layer.postDelayed(layer::finish, 2 * (layer.flyMs + layer.burstMs));
        flown.put(chat, taken);
        return true;
    }

    /** Forgets the tap behind [chat], when it opened some other way and has no row to fly back to. */
    static void forget(Object chat) {
        flown.remove(chat);
    }

    /**
     * The picture's flight backwards, when a chat that was flown open closes: the chat goes, and the picture flies
     * from the header back down to its row. Returns how long the chat is kept drawn while it goes [ms], or 0 when
     * there is nothing to fly back to.
     */
    static long exit(Object chat) {
        try {
            Pick taken = flown.remove(chat);
            if (taken == null || !ChatReveal.on()) return 0;
            Activity activity = taken.activity.get();
            View chatView = ChatAnimation.viewOf(chat);
            if (activity == null || activity.isFinishing() || chatView == null || !chatView.isShown()) return 0;
            View decor = activity.getWindow().peekDecorView();
            if (!(decor instanceof ViewGroup) || decor.getWidth() <= 0 || decor.getHeight() <= 0) return 0;
            Layer layer = new Layer(activity, taken, chat, true);
            layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            layer.setElevation(1000f * decor.getResources().getDisplayMetrics().density);
            layer.setOutlineProvider(null);
            ((ViewGroup) decor).addView(layer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            layer.postDelayed(layer::finish, 2 * (layer.flyMs + layer.burstMs));
            return ChatReveal.timed(LEAVE_MS);
        } catch (RuntimeException error) {
            Settings.hookFailed(ChatReveal.KEY, "Can't animate a chat", error);
            return 0;
        }
    }

    /** The header picture in [chat]: a small square view near where a header shows it, or null. */
    static RectF headerPicture(View chat, float wantX, float wantY, float density) {
        RectF best = null;
        double bestAway = 28f * density;
        ArrayDeque<View> todo = new ArrayDeque<>();
        todo.add(chat);
        while (!todo.isEmpty()) {
            View view = todo.poll();
            if (view.getVisibility() != View.VISIBLE) continue;
            if (squareBetween(view, 28f * density, 52f * density)) {
                RectF at = boundsOf(view);
                // A chat that slides or hasn't been laid out yet is off its place, and so too far to count.
                double away = Math.hypot(at.centerX() - wantX, at.centerY() - wantY);
                if (away < bestAway) {
                    best = at;
                    bestAway = away;
                }
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) todo.add(group.getChildAt(i));
            }
        }
        return best;
    }

    /** The layer over the window. It takes no touches. */
    static final class Layer extends View {
        private final Pick pick;
        private final Object chat;
        private final float density;
        private final RectF to;
        private final RectF now = new RectF();
        private final Paint backdrop = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint facePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint plain = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final BitmapShader faceShader;
        private final android.graphics.Matrix matrix = new android.graphics.Matrix();
        private final Path hole = new Path();
        private final TimeInterpolator flight = new PathInterpolator(0.3f, 0f, 0.1f, 1f);
        private final TimeInterpolator burst = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
        private final int blank;
        /** Read once, so moving the slider can't change a flight that's under way. */
        final long flyMs = ChatReveal.timed(FLY_MS);
        final long burstMs = ChatReveal.timed(BURST_MS);
        final long landMs = ChatReveal.timed(LAND_MS);
        private long elapsed;
        private long last;
        private boolean bursting;
        private boolean found;
        /** A layer that flies the picture back to its row while the chat closes, instead of opening one. */
        private final boolean leaving;

        Layer(Context context, Pick pick, Object chat, boolean leaving) {
            super(context);
            this.pick = pick;
            this.chat = chat;
            this.leaving = leaving;
            density = getResources().getDisplayMetrics().density;
            if (pick.screen != null) {
                backdrop.setShader(new BitmapShader(pick.screen, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
            faceShader = new BitmapShader(pick.face, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            facePaint.setShader(faceShader);
            ring.setStyle(Paint.Style.STROKE);
            // The row's own background, read just outside the picture, fills the place it lifts off from.
            int tint;
            if (pick.screen == null) {
                tint = pick.blank;
            } else {
                int x = Math.max(0, Math.round(pick.from.left - 4 * density));
                int y = Math.min(pick.screen.getHeight() - 1, Math.round(pick.from.centerY()));
                tint = pick.screen.getPixel(x, y);
                pick.blank = tint;
            }
            blank = tint;
            Activity host = pick.activity.get();
            View window = host == null ? null : host.getWindow().peekDecorView();
            float width = pick.screen != null ? pick.screen.getWidth()
                : window != null ? window.getWidth() : getResources().getDisplayMetrics().widthPixels;
            float centerX = ChatAnimation.rightToLeft() ? width - HEADER_X_DP * density : HEADER_X_DP * density;
            float centerY = statusHeight() + HEADER_Y_DP * density;
            float half = HEADER_SIZE_DP * density / 2f;
            to = new RectF(centerX - half, centerY - half, centerX + half, centerY + half);
            if (leaving) aim();
        }

        @SuppressWarnings("deprecation")
        private int statusHeight() {
            Activity activity = pick.activity.get();
            View decor = activity == null ? null : activity.getWindow().peekDecorView();
            WindowInsets insets = decor == null ? null : decor.getRootWindowInsets();
            return insets == null ? Math.round(24 * density) : insets.getSystemWindowInsetTop();
        }

        @Override protected void onDraw(Canvas canvas) {
            long time = SystemClock.uptimeMillis();
            if (last != 0) elapsed += Math.min(MAX_STEP_MS, time - last);
            last = time;
            if (leaving) {
                drawLeaving(canvas);
                return;
            }
            if (elapsed >= flyMs + burstMs) {
                post(this::finish);
                return;
            }
            if (!found && elapsed < flyMs * 0.6f) aim();
            if (elapsed < flyMs) drawFlight(canvas, flight.getInterpolation(elapsed / (float) flyMs));
            else drawBurst(canvas, (elapsed - flyMs) / (float) burstMs);
            postInvalidateOnAnimation();
        }

        /** Swaps the usual header place for the real picture's, once the chat has laid it out. */
        private void aim() {
            View view = ChatAnimation.viewOf(chat);
            if (view == null) return;
            RectF real = headerPicture(view, to.centerX(), to.centerY(), density);
            if (real != null) {
                to.set(real);
                found = true;
            }
        }

        private void drawFlight(Canvas canvas, float t) {
            if (!leaving) canvas.drawRect(0, 0, getWidth(), getHeight(), backdrop);
            plain.setColor(blank);
            canvas.drawRect(pick.from, plain);
            // The list dims a little, so the picture reads as lifted off it.
            plain.setColor((int) (40 * t) << 24);
            canvas.drawRect(0, 0, getWidth(), getHeight(), plain);
            // Up first, then across: a curve through the point above where it started.
            float x = curve(pick.from.centerX(), pick.from.centerX(), to.centerX(), t);
            float y = curve(pick.from.centerY(), to.centerY(), to.centerY(), t);
            float size = pick.from.width() + (to.width() - pick.from.width()) * t;
            float lift = (float) Math.sin(Math.PI * t);
            if (leaving) trail(canvas, t);
            drawFace(canvas, x, y, size * (1f + 0.28f * lift), 1f, lift);
        }

        /** The flight played backwards: the picture goes from the header's place down to its row. */
        private void drawLeaving(Canvas canvas) {
            if (elapsed >= flyMs + landMs) {
                post(this::finish);
                return;
            }
            if (elapsed < flyMs) drawFlight(canvas, flight.getInterpolation(1f - elapsed / (float) flyMs));
            else drawLanding(canvas, (elapsed - flyMs) / (float) landMs);
            postInvalidateOnAnimation();
        }

        /** Back at its row: the picture squashes in a little, springs back, and a soft ring spreads from it. */
        private void drawLanding(Canvas canvas, float linear) {
            plain.setColor(blank);
            canvas.drawRect(pick.from, plain);
            float x = pick.from.centerX();
            float y = pick.from.centerY();
            float size = pick.from.width();
            // Down to 88%, over to 106%, then rest at 100%.
            float spring = (float) (Math.exp(-5.0 * linear) * Math.cos(2.0 * Math.PI * 1.25 * linear));
            float scale = 1f - 0.12f * spring;
            float out = 1f - (1f - linear) * (1f - linear);
            ring.setColor(0xffffffff);
            ring.setAlpha((int) (150 * (1f - out)));
            ring.setStrokeWidth((1f + 3f * (1f - out)) * density);
            float radius = size * pick.corner + (size * 0.5f) * (1f + 0.9f * out);
            canvas.drawCircle(x, y, radius, ring);
            drawFace(canvas, x, y, size * scale, 1f, 0f);
        }

        /** Faint copies of the picture along the way it came from, so a flying picture leaves a short trail. */
        private void trail(Canvas canvas, float t) {
            for (int i = 3; i >= 1; i--) {
                float back = Math.min(1f, t + i * 0.09f);
                if (back <= t) continue;
                float gx = curve(pick.from.centerX(), pick.from.centerX(), to.centerX(), back);
                float gy = curve(pick.from.centerY(), to.centerY(), to.centerY(), back);
                float gs = pick.from.width() + (to.width() - pick.from.width()) * back;
                drawFace(canvas, gx, gy, gs, 0.30f / i, 0f);
            }
        }

        private static float curve(float a, float bend, float b, float t) {
            float u = 1f - t;
            return u * u * a + 2f * u * t * bend + t * t * b;
        }

        private void drawBurst(Canvas canvas, float linear) {
            if (!bursting) {
                bursting = true;
                // The messages come in as the hole opens over them.
                post(() -> ChatReveal.startAfterFlight(ChatAnimation.viewOf(chat)));
            }
            float t = burst.getInterpolation(linear);
            float x = to.centerX();
            float y = to.centerY();
            float far = (float) Math.hypot(Math.max(x, getWidth() - x), Math.max(y, getHeight() - y));
            float radius = to.width() / 2f + (far - to.width() / 2f) * t;
            // Everything outside the circle is still the list. Inside it the real chat shows through.
            hole.reset();
            hole.setFillType(Path.FillType.EVEN_ODD);
            hole.addRect(0, 0, getWidth(), getHeight(), Path.Direction.CW);
            hole.addCircle(x, y, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipRect(0, 0, getWidth(), getHeight());
            canvas.drawPath(hole, backdrop);
            plain.setColor((int) (40 * (1f - t)) << 24);
            canvas.drawPath(hole, plain);
            ring.setColor(0xffffffff);
            ring.setAlpha((int) (190 * (1f - t)));
            ring.setStrokeWidth((1f + 5f * (1f - t)) * density);
            canvas.drawCircle(x, y, radius, ring);
            canvas.restore();
            // The picture pops and fades, leaving the header's own where it was.
            float pop = Math.min(1f, linear / 0.45f);
            drawFace(canvas, x, y, to.width() * (1f + 0.35f * (float) Math.sin(Math.PI * pop)), 1f - pop * pop, 0f);
        }

        private void drawFace(Canvas canvas, float x, float y, float size, float alpha, float lift) {
            now.set(x - size / 2f, y - size / 2f, x + size / 2f, y + size / 2f);
            float radius = size * pick.corner;
            if (lift > 0.01f) {
                float drop = 5f * density * lift;
                for (int i = 3; i >= 1; i--) {
                    float grow = i * 2f * density * lift;
                    plain.setColor(0x12000000);
                    canvas.drawRoundRect(now.left - grow, now.top - grow + drop, now.right + grow, now.bottom + grow + drop,
                        radius + grow, radius + grow, plain);
                }
            }
            matrix.setScale(size / pick.face.getWidth(), size / pick.face.getHeight());
            matrix.postTranslate(now.left, now.top);
            faceShader.setLocalMatrix(matrix);
            facePaint.setAlpha((int) (255 * Math.max(0f, alpha)));
            canvas.drawRoundRect(now, radius, radius, facePaint);
        }

        void finish() {
            if (!(getParent() instanceof ViewGroup)) return;
            ((ViewGroup) getParent()).removeView(this);
            if (leaving) return;
            // The picture of the list isn't needed any more, and a chat that flew open can hold on to it for long.
            pick.screen = null;
            // A flight cut short before the burst still gets its messages' entrance.
            if (!bursting) ChatReveal.startAfterFlight(ChatAnimation.viewOf(chat));
            bursting = true;
        }
    }
}

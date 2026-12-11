package app.zhwiimessenger.extension;

import android.graphics.RectF;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * With the Telegram-style look on, the call and video buttons leave the chat's top bar and go into the info button,
 * the way Telegram keeps calls in its menu: tapping the info button opens a menu with the call, the video call and the
 * chat's info. The two buttons stay where they are, only hidden, so the menu just taps them; their own names, the ones
 * a screen reader says in the phone's language, label the rows. Messenger's buttons are found by where they sit: the
 * last three small buttons on the right half of the bar, call, video, info. A bar with fewer is left alone.
 */
final class TelegramCalls {
    /** Each top bar's folded buttons. */
    private static final Map<View, Folded> folded = new WeakHashMap<>();

    private static final class Folded {
        final WeakReference<View> call, video, info;

        Folded(View call, View video, View info) {
            this.call = new WeakReference<>(call);
            this.video = new WeakReference<>(video);
            this.info = new WeakReference<>(info);
        }

        boolean alive() {
            View c = call.get(), v = video.get(), i = info.get();
            return c != null && v != null && i != null && c.isAttachedToWindow() && v.isAttachedToWindow()
                && i.isAttachedToWindow() && i.getVisibility() == View.VISIBLE;
        }
    }

    private TelegramCalls() { }

    /** Before every frame while the look is on: folds the buttons in, or keeps them folded when Litho showed them again. */
    static void fold(View bar, float density) {
        if (bar == null) return;
        Folded had = folded.get(bar);
        if (had != null && had.alive()) {
            hide(had.call.get());
            hide(had.video.get());
            return;
        }
        unfold(bar);
        List<View> right = rightButtons(bar, density);
        if (right.size() < 3) return;
        View info = right.get(right.size() - 1), video = right.get(right.size() - 2), call = right.get(right.size() - 3);
        folded.put(bar, new Folded(call, video, info));
        hide(call);
        hide(video);
        info.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.setPressed(true);
                        return true;
                    case MotionEvent.ACTION_UP:
                        view.setPressed(false);
                        if (event.getX() >= 0 && event.getY() >= 0 && event.getX() <= view.getWidth() && event.getY() <= view.getHeight()) {
                            menu(view, call, video);
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        view.setPressed(false);
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /** Puts the buttons back as they were. */
    static void unfold(View bar) {
        Folded had = bar == null ? null : folded.remove(bar);
        if (had == null) return;
        View call = had.call.get(), video = had.video.get(), info = had.info.get();
        if (call != null && call.getVisibility() == View.INVISIBLE) call.setVisibility(View.VISIBLE);
        if (video != null && video.getVisibility() == View.INVISIBLE) video.setVisibility(View.VISIBLE);
        if (info != null) info.setOnTouchListener(null);
    }

    private static void hide(View button) {
        if (button != null && button.getVisibility() == View.VISIBLE) button.setVisibility(View.INVISIBLE);
    }

    /** The menu under the info button. A tap on a row taps the button it stands for, hidden or not. */
    private static void menu(View info, View call, View video) {
        try {
            PopupMenu popup = new PopupMenu(info.getContext(), info, android.view.Gravity.END);
            Menu items = popup.getMenu();
            items.add(0, 1, 0, label(call, "Audio call"));
            items.add(0, 2, 1, label(video, "Video call"));
            items.add(0, 3, 2, label(info, "Chat info"));
            popup.setOnMenuItemClickListener(item -> {
                View target = item.getItemId() == 1 ? call : item.getItemId() == 2 ? video : info;
                target.performClick();
                return true;
            });
            popup.show();
        } catch (RuntimeException error) {
            Settings.hookFailedPrivately(IosBars.ZHWII, "Can't open the call menu", error);
            info.performClick();
        }
    }

    private static CharSequence label(View button, String fallback) {
        CharSequence said = button.getContentDescription();
        return said != null && said.toString().trim().length() > 0 ? said : fallback;
    }

    /** The small clickable buttons on the right half of [bar], left to right. */
    static List<View> rightButtons(View bar, float d) {
        List<View> views = new ArrayList<>();
        List<RectF> at = new ArrayList<>();
        collect(bar, 0f, 0f, views, at, 0);
        List<View> right = new ArrayList<>();
        List<Float> lefts = new ArrayList<>();
        for (int i = 0; i < views.size(); i++) {
            RectF box = at.get(i);
            if (box.width() > 64 * d || box.height() > 64 * d || box.centerX() <= bar.getWidth() * 0.5f) continue;
            int slot = 0;
            while (slot < lefts.size() && lefts.get(slot) < box.left) slot++;
            lefts.add(slot, box.left);
            right.add(slot, views.get(i));
        }
        return right;
    }

    private static void collect(View group, float x, float y, List<View> views, List<RectF> at, int depth) {
        if (!(group instanceof ViewGroup) || depth > 6 || views.size() > 40) return;
        ViewGroup parent = (ViewGroup) group;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() <= 0 || child.getHeight() <= 0) continue;
            float left = x + child.getLeft() + child.getTranslationX();
            float top = y + child.getTop() + child.getTranslationY();
            if (child.isClickable()) {
                views.add(child);
                at.add(new RectF(left, top, left + child.getWidth(), top + child.getHeight()));
            } else {
                collect(child, left, top, views, at, depth + 1);
            }
        }
    }
}

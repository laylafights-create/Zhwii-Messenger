/*
 * Copyright 2026 ZhwiiMessenger contributors
 *
 * The settings menu: the sections in five named groups, each group a rounded card under its own small label. A row
 * has the section's icon in white on a small colored square, its name, under it the switches that are on (or how many
 * the section has), a pill with how many are on when any are, and a chevron. A row opens its section on a page of its
 * own, and Back returns here.
 */
package app.zhwiimessenger.extension;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

final class SettingsMenu {
    /** Tag of the whole menu, and the prefix of each row's tag, for the tests. */
    static final String MENU = "menu";
    static final String ROW = "menu_";
    /** A row's count is tagged ROW + COUNT + id, its name ROW + TITLE + id, its line of switches on ROW + ON + id. */
    static final String COUNT = "count_";
    static final String TITLE = "title_";
    static final String ON = "on_";
    static final String ICON = "icon_";
    static final String GROUP = "group_";

    /** The sections that get a row, in the cards they sit in, top to bottom. */
    static final String[][] GROUPS = {
        {"inbox", "navigation", "chat_menu"},
        {"conversations", "stickers", "animations"},
        {"theme", "tab_bar", "telegram"},
        {"photos_videos", "calls", "notifications", "links_bubbles"},
        {"privacy", "tracking"}};
    /** The label over each group's card, a SettingsText id, in the order of GROUPS. */
    static final String[] GROUP_NAMES = {"menu_group_chats", "menu_group_in_chat", "menu_group_look", "menu_group_media", "menu_group_privacy"};
    /** Each section's square, in the same color on light and dark: the icon on it is always white. */
    private static final String[] SECTIONS = {"inbox", "navigation", "chat_menu", "conversations", "stickers", "animations",
        "theme", "tab_bar", "photos_videos", "calls", "notifications", "links_bubbles", "privacy", "tracking", "telegram"};
    private static final int[] FILLS = {0xFF2E7CF6, 0xFF7B61FF, 0xFF0F9C9C, 0xFFE58A00, 0xFFD9A100, 0xFFE0408A,
        0xFF8B5CF6, 0xFF3B82F6, 0xFF0E9F6E, 0xFF1FA84F, 0xFFE5484D, 0xFF0597B5, 0xFF5B6678, 0xFF0B8BD0, 0xFF2AABEE};

    private SettingsMenu() { }

    /** The color of a section's square. */
    static int color(String id) {
        for (int i = 0; i < SECTIONS.length; i++) if (SECTIONS[i].equals(id)) return FILLS[i];
        return FILLS[FILLS.length - 2];
    }

    /** The accent at about an eighth of its strength, for the pill and the status card. */
    static int soft(int accent) { return (accent & 0x00FFFFFF) | 0x24000000; }

    /** A card: the card color with 16 dp corners and no outline. */
    static GradientDrawable card(SettingsUi ui) {
        GradientDrawable card = new GradientDrawable();
        card.setColor(ui.card);
        card.setCornerRadius(ui.dp(16));
        return card;
    }

    /**
     * The menu for the sections in available, or null when none of them is. open gets a row's section id when it is
     * tapped; counts gives the count of a section, like 3/4; names gives the switches on, or an empty text for none.
     */
    static ViewGroup create(Context context, SettingsUi ui, SettingsText text, List<String> available,
            Consumer<String> open, Function<String, String> counts, Function<String, String> names, Function<String, String> icons) {
        LinearLayout menu = ui.column();
        menu.setTag(MENU);
        boolean any = false;
        for (int g = 0; g < GROUPS.length; g++) {
            List<String> ids = new ArrayList<>();
            for (String id : GROUPS[g]) if (available.contains(id)) ids.add(id);
            if (ids.isEmpty()) continue;
            TextView label = ui.text(text.get(GROUP_NAMES[g]), 13, ui.muted, false);
            label.setTag(GROUP + g);
            label.setAccessibilityHeading(true);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
            labelParams.topMargin = ui.dp(any ? 14 : 4);
            labelParams.bottomMargin = ui.dp(6);
            labelParams.setMarginStart(ui.dp(16));
            menu.addView(label, labelParams);
            LinearLayout card = ui.column();
            card.setBackground(card(ui));
            card.setClipToOutline(true);
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                if (i > 0) {
                    View line = new View(context);
                    line.setBackgroundColor(ui.line);
                    LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(-1, ui.dp(1));
                    // Under the words, not the square: 14 dp in, 30 dp of square and 14 dp after it.
                    lineParams.setMarginStart(ui.dp(58));
                    card.addView(line, lineParams);
                }
                View row = row(ui, text, id, counts.apply(id), names.apply(id), icons.apply(id));
                row.setOnClickListener(tapped -> open.accept(tag(tapped)));
                card.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            menu.addView(card, new LinearLayout.LayoutParams(-1, -2));
            any = true;
        }
        return any ? menu : null;
    }

    /** Puts the counts and the lines of switches on right again after a switch changed. */
    static void refresh(View menu, Function<String, String> counts, Function<String, String> names) {
        if (menu == null) return;
        for (String[] group : GROUPS) for (String id : group) {
            String count = counts.apply(id);
            View badge = menu.findViewWithTag(ROW + COUNT + id);
            if (badge instanceof TextView) {
                String now = onPart(count);
                if (!now.contentEquals(((TextView) badge).getText())) ((TextView) badge).setText(now);
                badge.setVisibility("0".equals(now) ? View.GONE : View.VISIBLE);
            }
            View line = menu.findViewWithTag(ROW + ON + id);
            if (line instanceof TextView) {
                String now = names.apply(id);
                if (now.isEmpty()) now = String.valueOf(TOTALS.get(line));
                if (!now.contentEquals(((TextView) line).getText())) ((TextView) line).setText(now);
            }
        }
    }

    /** Each row's "N controls" line, for when no switch is on. Weak, so a closed settings screen takes its rows with it. */
    private static final java.util.Map<View, String> TOTALS = new java.util.WeakHashMap<>();

    /** The switches on, from a count like 3/4. */
    static String onPart(String count) {
        int slash = count.indexOf('/');
        return slash < 0 ? count : count.substring(0, slash);
    }

    /** All the section's switches, from a count like 3/4. */
    static int totalPart(String count) {
        int slash = count.indexOf('/');
        try { return slash < 0 ? 0 : Integer.parseInt(count.substring(slash + 1).trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static String tag(View row) {
        return row.getTag().toString().substring(ROW.length());
    }

    /** One row: the colored square with the icon, the name over its second line, the pill and the chevron. */
    private static LinearLayout row(SettingsUi ui, SettingsText text, String id, String count, String names, String icon) {
        LinearLayout row = ui.row();
        row.setTag(ROW + id);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setMinimumHeight(ui.dp(60));
        row.setBackground(ui.interactive(0, 0, 0));
        // After the background, which would otherwise set the padding.
        row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        row.setContentDescription(text.get(id));
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                // A row that opens a section is a button to a screen reader.
                info.setClassName(Button.class.getName());
            }
        });

        ImageView mark = new ImageView(row.getContext());
        mark.setTag(ROW + ICON + id);
        mark.setImageDrawable(SettingsIcons.icon(row.getContext(), icon, 0xFFFFFFFF));
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mark.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        GradientDrawable square = new GradientDrawable();
        square.setColor(color(id));
        square.setCornerRadius(ui.dp(8));
        mark.setBackground(square);
        // Decoration only: the row's own description names the section.
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(mark, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

        LinearLayout words = ui.column();
        TextView title = ui.text(text.get(id), 16, ui.text, false);
        title.setTag(ROW + TITLE + id);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(title, new LinearLayout.LayoutParams(-1, -2));
        String total = text.get("menu_controls", totalPart(count));
        TextView on = ui.text(names.isEmpty() ? total : names, 12, ui.muted, false);
        on.setTag(ROW + ON + id);
        TOTALS.put(on, total);
        on.setMaxLines(1);
        on.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Said with the row's name already, so a screen reader doesn't read the line twice.
        on.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams onParams = new LinearLayout.LayoutParams(-1, -2);
        onParams.topMargin = ui.dp(1);
        words.addView(on, onParams);
        LinearLayout.LayoutParams wordsParams = new LinearLayout.LayoutParams(0, -2, 1f);
        wordsParams.setMarginStart(ui.dp(14));
        row.addView(words, wordsParams);

        // How many are on, in the accent, only while any are.
        TextView badge = ui.text(onPart(count), 12, ui.accent, true);
        badge.setTag(ROW + COUNT + id);
        badge.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(soft(ui.accent));
        pill.setCornerRadius(ui.dp(10));
        badge.setBackground(pill);
        badge.setVisibility("0".equals(onPart(count)) ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(-2, -2);
        badgeParams.setMarginStart(ui.dp(8));
        row.addView(badge, badgeParams);

        TextView chevron = ui.text(String.valueOf((char) 0x203a), 20, ui.muted, false);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // The glyph mirrors in a right-to-left paragraph, and it should keep pointing the way the row goes.
        chevron.setTextDirection(View.TEXT_DIRECTION_LTR);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(-2, -2);
        chevronParams.setMarginStart(ui.dp(8));
        row.addView(chevron, chevronParams);
        return row;
    }
}

package app.zhwiimessenger.extension;

import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SettingsNavigationTest {
    @Before public void reset() {
        Settings.initialize(RuntimeEnvironment.getApplication());
        Settings.preferences.edit().clear().commit();
        OpenSections.all();
    }

    /** #207: a heading counts its switches on out of those shown, follows every change, and counts a search's matches. */
    @Test public void sectionHeadingsCountTheSwitchesOnOutOfThoseShown() {
        int total = 0;
        for (String[] spec : SettingsActivity.CONTROLS) if ("inbox".equals(spec[3]) && Settings.installed.contains(spec[0])) total++;
        assertTrue(total > 1);
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            TextView tally = (TextView) ((android.view.ViewGroup) root.findViewWithTag("section_inbox")).getChildAt(1);
            assertEquals("0/" + total, tally.getText().toString());
            assertEquals("0 of " + total + " on", tally.getContentDescription().toString());
            root.findViewWithTag("people").performClick();
            assertEquals("1/" + total, tally.getText().toString());
            assertEquals("1 of " + total + " on", tally.getContentDescription().toString());
            // A change made anywhere else shows too.
            Settings.preferences.edit().putBoolean("stories", true).commit();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("2/" + total, tally.getText().toString());
            // A search counts out of what it found.
            EditText search = root.findViewWithTag("find_control");
            search.setText("People You May Know");
            String[] counted = tally.getText().toString().split("/");
            assertEquals("1", counted[0]);
            assertTrue(tally.getText().toString(), Integer.parseInt(counted[1]) < total);
            search.setText("");
            assertEquals("2/" + total, tally.getText().toString());
        }
    }

    /** #207 on a phone: `Page up and page down buttons` was nowhere in settings. Every switch under another gets a row. */
    @Test public void everySwitchThatSitsUnderAnotherHasItsRow() {
        assertTrue(Settings.installed.contains(ChatJump.KEY));
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            java.util.List<String> missing = new java.util.ArrayList<>();
            for (java.util.Map.Entry<String, String> sub : Settings.SUB_SWITCHES.entrySet()) {
                if (!Settings.installed.contains(sub.getValue())) continue;
                // The log's Menu row switch adds to the Menu row control, so it only shows where that one is installed.
                if (MessageLogButton.MENU_KEY.equals(sub.getKey()) && !Settings.installed.contains("menu_row")) continue;
                if (root.findViewWithTag(sub.getKey()) == null) missing.add(sub.getKey() + " under " + sub.getValue());
            }
            assertEquals("[]", missing.toString());
        }
    }

    /** #207: searching for a reset leads to Back to defaults on the App tab, and brings back a hidden Quick setups. */
    @Test public void searchingResetLeadsToBackToDefaults() {
        Settings.preferences.edit().putBoolean(SettingsActivity.HIDE_QUICK_SETUPS, true).commit();
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            View link = root.findViewWithTag("find_reset");
            assertEquals(View.GONE, link.getVisibility());
            EditText search = root.findViewWithTag("find_control");
            for (String query : new String[] {"reset", "Reset settings", "back to defaults"}) {
                search.setText(query);
                assertEquals(query, View.VISIBLE, link.getVisibility());
            }
            search.setText("r");
            assertEquals(View.GONE, link.getVisibility());
            search.setText("reset");
            link.performClick();
            assertEquals(View.VISIBLE, root.findViewWithTag("app_page").getVisibility());
            assertFalse(Settings.preferences.getBoolean(SettingsActivity.HIDE_QUICK_SETUPS, true));
            assertTrue(root.findViewWithTag("quick_defaults").isShown());
            search.setText("stickers");
            assertEquals(View.GONE, link.getVisibility());
        }
    }

    /** The Controls page is a menu of tiles: a tile opens one section on a page of its own, and Back returns to the menu. */
    @Test public void aTileOpensOneSectionAndBackReturnsToTheMenu() {
        OpenSections.only();
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            // The menu alone: tiles, and no list of sections under them.
            assertTrue(root.findViewWithTag("menu").isShown());
            assertTrue(root.findViewWithTag("menu_inbox").isShown());
            assertFalse(root.findViewWithTag("section_inbox").isShown());
            assertFalse(root.findViewWithTag("people").isShown());
            root.findViewWithTag("menu_inbox").performClick();
            assertTrue(root.findViewWithTag("section_inbox").isShown());
            assertTrue(root.findViewWithTag("people").isShown());
            assertFalse(root.findViewWithTag("typing").isShown());
            assertFalse(root.findViewWithTag("menu").isShown());
            // Its heading is a plain label: nothing to tap, nothing to fold.
            View header = root.findViewWithTag("section_inbox");
            assertFalse(header.isClickable());
            android.view.accessibility.AccessibilityNodeInfo info = header.createAccessibilityNodeInfo();
            assertTrue(info.isHeading());
            assertFalse(info.getActionList().contains(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE));
            assertFalse(info.getActionList().contains(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND));
            // Opening a section is a view choice, not a setting: nothing reaches the saved choices.
            assertEquals(java.util.Map.of(), Settings.preferences.getAll());
            // Back goes to the menu and stays in settings.
            screen.get().onBackPressed();
            assertFalse(screen.get().isFinishing());
            assertTrue(root.findViewWithTag("menu").isShown());
            assertFalse(root.findViewWithTag("people").isShown());
            // Another tile shows its own section only.
            root.findViewWithTag("menu_conversations").performClick();
            assertTrue(root.findViewWithTag("typing").isShown());
            assertFalse(root.findViewWithTag("people").isShown());
            // The App tab's sections are still a list that folds.
            root.findViewWithTag("tab_app").performClick();
            assertFalse(root.findViewWithTag("light").isShown());
            root.findViewWithTag("section_appearance").performClick();
            assertTrue(root.findViewWithTag("light").isShown());
            assertTrue(root.findViewWithTag("restart_messenger").isShown());
        }
    }

    /** A search shows every match under its section's heading, and clearing it brings the menu back. */
    @Test public void searchShowsMatchesUnderTheirSectionsAndClearingBringsTheMenuBack() {
        OpenSections.only();
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            TextView count = root.findViewWithTag("search_status");
            EditText search = root.findViewWithTag("find_control");
            search.setText("People You May");
            assertTrue(root.findViewWithTag("people").isShown());
            assertTrue(root.findViewWithTag("section_inbox").isShown());
            assertFalse(root.findViewWithTag("menu").isShown());
            assertEquals(ExpectedTotals.shown(1), count.getText().toString());
            search.setText("People You May Know");
            assertTrue(root.findViewWithTag("people").isShown());
            search.setText("no matching control");
            assertEquals(View.VISIBLE, root.findViewWithTag("empty_state").getVisibility());
            root.findViewWithTag("clear_filters").performClick();
            assertEquals(ExpectedTotals.shown(ExpectedTotals.CONTROLS), count.getText().toString());
            assertEquals(View.GONE, root.findViewWithTag("empty_state").getVisibility());
            assertFalse(root.findViewWithTag("people").isShown());
            assertFalse(root.findViewWithTag("section_inbox").isShown());
            assertTrue(root.findViewWithTag("menu").isShown());
        }
    }

    /** A link or a release walk can ask for a section, so a row inside it is one tap away. */
    @Test public void theOpenExtraOpensItsSection() {
        OpenSections.only();
        android.content.Intent intent = new android.content.Intent(RuntimeEnvironment.getApplication(), SettingsActivity.class)
            .putExtra(SettingsActivity.OPEN_EXTRA, "inbox");
        try (var screen = Robolectric.buildActivity(SettingsActivity.class, intent).setup()) {
            View root = screen.get().getWindow().getDecorView();
            assertTrue(root.findViewWithTag("people").isShown());
            assertFalse(root.findViewWithTag("typing").isShown());
        }
    }

    @Test public void photoAndVideoControlsHaveTheirOwnSection() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            android.widget.LinearLayout group = root.findViewWithTag("photos_videos");
            android.widget.LinearLayout heading = (android.widget.LinearLayout) group.getChildAt(0);
            assertEquals("PHOTOS AND VIDEOS", ((TextView) heading.getChildAt(0)).getText().toString());
            for (String key : new String[] {"original_photo", "original_video", "xhe_audio", "media_caption", "recent_media", "save_voice", "save_voice_menu", "share_story", "system_camera", "external_gallery", "gallery_to_chat", "paste_photo", "instant_gallery", "view_once_anywhere"})
                assertTrue(key + " should sit in Photos and videos", inside(root.findViewWithTag(key), group));
            assertFalse(inside(root.findViewWithTag("typing"), group));
            assertEquals(View.VISIBLE, group.getVisibility());
            assertEquals("0/14",((TextView) heading.getChildAt(1)).getText().toString());
        }
    }

    /** English headings keep English capitals on a phone whose own would dot the I, here Azerbaijani, which has no table. */
    @Test @org.robolectric.annotation.Config(qualifiers = "az-rAZ") public void headingsUseEnglishCapitalsOnATurkishPhone() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            assertEquals("LINKS AND BUBBLES", heading(screen.get(), "links_bubbles"));
            assertEquals("PRIVACY", heading(screen.get(), "privacy"));
        }
    }

    /** Turkish headings take Turkish capitals: the i in Gizlilik keeps its dot. */
    @Test @org.robolectric.annotation.Config(qualifiers = "tr-rTR") public void turkishHeadingsUseTurkishCapitals() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            assertEquals("BAĞLANTILAR VE BALONLAR", heading(screen.get(), "links_bubbles"));
            assertEquals("G" + DOTTED_I + "ZL" + DOTTED_I + "L" + DOTTED_I + "K", heading(screen.get(), "privacy"));
        }
    }

    /** Turkish capital dotted I, written by number so the source stays plain. */
    private static final char DOTTED_I = (char) 0x0130;

    private static String heading(SettingsActivity activity, String section) {
        android.widget.LinearLayout group = activity.getWindow().getDecorView().findViewWithTag(section);
        android.widget.LinearLayout heading = (android.widget.LinearLayout) group.getChildAt(0);
        return ((TextView) heading.getChildAt(0)).getText().toString();
    }

    private static boolean inside(View view, View group) {
        for (android.view.ViewParent parent = view.getParent(); parent != null; parent = parent.getParent())
            if (parent == group) return true;
        return false;
    }

    @Test public void selectedTabIsMessengerBlueInBothThemesAndTheWordmarkStaysOnOneLine() {
        for (boolean light : new boolean[] {false, true}) {
            Settings.preferences.edit().putBoolean("light", light).commit();
            try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
                View root = screen.get().getWindow().getDecorView();
                SettingsUi ui = new SettingsUi(screen.get(), light);
                // Messenger's own button blue, with white text, in both themes.
                assertEquals(0xff0866ff, ui.accentFill);
                assertEquals(ui.accentFill, ui.selected);
                assertEquals(0xffffffff, ((TextView) root.findViewWithTag("tab_controls")).getCurrentTextColor());
                assertEquals(ui.muted, ((TextView) root.findViewWithTag("tab_app")).getCurrentTextColor());
                // The banner and its "Make Messenger yours" line are gone: the toolbar is the name and the tabs.
                assertFalse(SettingsText.ENGLISH.containsKey("tagline"));
                TextView wordmark = root.findViewWithTag("wordmark");
                assertEquals(1, wordmark.getMaxLines());
                assertEquals(TextView.AUTO_SIZE_TEXT_TYPE_UNIFORM, wordmark.getAutoSizeTextType());
            }
        }
    }

    @Test public void clearingTheQueryReturnsFocusToSearch() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            EditText search = root.findViewWithTag("find_control");
            View clear = root.findViewWithTag("clear_query");
            assertEquals(View.GONE, clear.getVisibility());
            search.setText("no matching control");
            assertEquals(View.VISIBLE, clear.getVisibility());
            clear.performClick();
            assertEquals("", search.getText().toString());
            assertEquals(ExpectedTotals.shown(ExpectedTotals.CONTROLS), ((TextView) root.findViewWithTag("search_status")).getText().toString());
            assertTrue(search.hasFocus());
            assertEquals(View.GONE, clear.getVisibility());
        }
    }

    @Test public void theRecreatedPageReplacesTheThemeSwitchToast() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            ((Switch) screen.get().getWindow().getDecorView().findViewWithTag("light")).performClick();
            Toast themeToast = ShadowToast.getLatestToast();
            assertEquals("Light theme is on", ShadowToast.getTextOfLatestToast());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            ((Switch) screen.get().getWindow().getDecorView().findViewWithTag("people")).performClick();
            assertTrue(Shadows.shadowOf(themeToast).isCancelled());
            assertEquals("Hide People You May Know is on", ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void pageAndFilterSurviveThemeRecreationWithoutChangingControls() {
        Bundle state = new Bundle();
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            ((Switch) root.findViewWithTag("people")).performClick();
            // Each word on its own: "People You" alone also finds Hide growth prompts ("people", "your").
            ((EditText) root.findViewWithTag("find_control")).setText("People You May");
            root.findViewWithTag("tab_app").performClick();
            assertEquals(View.GONE, root.findViewWithTag("controls_page").getVisibility());
            assertEquals(View.VISIBLE, root.findViewWithTag("app_page").getVisibility());
            ((Switch) root.findViewWithTag("light")).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(Settings.preferences.getBoolean("light", false));
            assertEquals(View.VISIBLE, screen.get().getWindow().getDecorView().findViewWithTag("app_page").getVisibility());
            screen.get().onSaveInstanceState(state);
        }
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).create(state).start().resume().visible()) {
            View root = screen.get().getWindow().getDecorView();
            assertEquals(View.VISIBLE, root.findViewWithTag("app_page").getVisibility());
            root.findViewWithTag("tab_controls").performClick();
            assertEquals("People You May", ((EditText) root.findViewWithTag("find_control")).getText().toString());
            assertEquals(ExpectedTotals.shown(1), ((TextView) root.findViewWithTag("search_status")).getText().toString());
            assertTrue(((Switch) root.findViewWithTag("people")).isChecked());
            assertTrue(Settings.enabled("people"));
        }
    }

    @Test public void enabledSummaryTracksChoicesAndPauseWithoutDiscardingThem() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            TextView count = root.findViewWithTag("enabled_count");
            assertEquals("0 controls enabled", count.getText().toString());
            ((Switch) root.findViewWithTag("people")).performClick();
            assertEquals("1 control enabled", count.getText().toString());
            ((Switch) root.findViewWithTag("stories")).performClick();
            assertEquals("2 controls enabled", count.getText().toString());
            ((Switch) root.findViewWithTag("paused")).performClick();
            assertEquals("Changes paused", count.getText().toString());
            assertFalse(Settings.hideStories());
            ((Switch) root.findViewWithTag("paused")).performClick();
            assertEquals("2 controls enabled", count.getText().toString());
            assertTrue(Settings.hideStories());
        }
    }

    @Test public void everySwitchHasAnAccessibleNameAndUsableTapTarget() {
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            float density = screen.get().getResources().getDisplayMetrics().density;
            for (String[] spec : SettingsActivity.CONTROLS) {
                Switch control = root.findViewWithTag(spec[0]);
                assertTrue(control.getContentDescription().toString().startsWith(spec[1]));
                assertTrue(control.getMinimumHeight() >= 48 * density);
                assertTrue(control.getMinimumWidth() >= 48 * density);
                assertTrue(((View) control.getParent()).getPaddingTop() > 0);
            }
            for (String key : SettingsActivity.EXPERIMENTAL) {
                assertTrue(key, root.findViewWithTag(key).getContentDescription().toString().contains("Experimental"));
            }
        }
    }

    @Test public void aButtonWithAShortLabelIsStillA48dpTapTarget() {
        var app = RuntimeEnvironment.getApplication();
        float density = app.getResources().getDisplayMetrics().density;
        SettingsUi ui = new SettingsUi(app, false);
        for (android.widget.Button button : new android.widget.Button[] {ui.button("OK"), ui.primaryButton("OK")}) {
            button.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            assertTrue(button.getMeasuredWidth() + " px", button.getMeasuredWidth() >= 48 * density);
            assertTrue(button.getMeasuredHeight() + " px", button.getMeasuredHeight() >= 48 * density);
        }
    }

    @Test public void largeTextOnANarrowScreenKeepsSwitchesWithinTheirRows() {
        RuntimeEnvironment.setQualifiers("w320dp-h800dp-mdpi");
        RuntimeEnvironment.setFontScale(2f);
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 320, 800);
            for (String[] spec : SettingsActivity.CONTROLS) {
                Switch control = root.findViewWithTag(spec[0]);
                View row = (View) control.getParent();
                assertTrue(row.getWidth() > 0);
                assertTrue(control.getLeft() >= 0);
                assertTrue(control.getRight() <= row.getWidth());
                assertTrue(control.getHeight() >= 48);
            }
            assertTrue(root.findViewWithTag("open_messenger").getWidth() > 0);
            root.findViewWithTag("tab_app").performClick();
            assertEquals(View.VISIBLE, root.findViewWithTag("app_page").getVisibility());
        }
    }

    // #228: Bulgarian's word for Open is twice as long, and the button's fixed width broke it over two lines.
    @Test @Config(sdk = 36) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void openStaysOnOneLineInEveryLanguage() {
        for (String language : new String[] {"en", "bg", "es", "it", "ru", "th", "tr", "vi", "zh-rTW"}) {
            RuntimeEnvironment.setQualifiers(language + "-w411dp-h891dp-xxhdpi");
            try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
                View root = screen.get().getWindow().getDecorView();
                root.measure(View.MeasureSpec.makeMeasureSpec(411 * 3, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(891 * 3, View.MeasureSpec.EXACTLY));
                root.layout(0, 0, 411 * 3, 891 * 3);
                TextView open = root.findViewWithTag("open_messenger");
                java.util.Locale locale = java.util.Locale.forLanguageTag(language.replace("-r", "-"));
                assertEquals(language, new SettingsText(locale).get("open"), open.getText().toString());
                assertEquals(language + " wraps " + open.getText(), 1, open.getLineCount());
                assertTrue(language + " leaves the title no room", open.getWidth() < 411 * 3 / 3);
            }
        }
    }

    // #157: on a 411 dp phone at a 1.15 font scale, Put gallery picks in the chat left its badge a sliver and
    // Experimental wrapped two letters per line into a tall empty bar beside the title.
    @Test @Config(sdk = 36) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void experimentalBadgesStayOneWholeLineBesideOrUnderTheirTitles() {
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-xxhdpi");
        RuntimeEnvironment.setFontScale(1.15f);
        try (var screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            View root = screen.get().getWindow().getDecorView();
            root.measure(View.MeasureSpec.makeMeasureSpec(411 * 3, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(891 * 3, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 411 * 3, 891 * 3);
            int checked = 0, stacked = 0;
            for (String key : SettingsActivity.EXPERIMENTAL) {
                TextView badge = root.findViewWithTag("badge_" + key);
                if (badge == null || badge.getWidth() == 0) continue;
                SettingsUi.TitleLine line = root.findViewWithTag("title_line_" + key);
                stacked += badgeSitsWhole(key, line, badge) ? 0 : 1;
                checked++;
            }
            assertTrue(checked + " rows", checked >= 10);
            assertTrue(root.<View>findViewWithTag("badge_gallery_to_chat").getWidth() > 0);
            assertTrue("no long title moved its badge under it", stacked > 0);
            assertTrue("every badge moved under its title", stacked < checked);
        }
    }

    @Test @Config(sdk = 36) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aBadgeGoesUnderItsTitleOnlyWhenTheTwoDontFitSideBySide() {
        // Under 360 dp the page uses its large-text layout, so a phone-sized screen.
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-xxhdpi");
        SettingsUi ui = new SettingsUi(RuntimeEnvironment.getApplication(), false);
        SettingsUi.TitleLine line = ui.titleLine();
        line.addView(ui.text("Put gallery picks in the chat", 16, ui.text, true), new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView badge = ui.text("Experimental", 11, ui.warning, false);
        line.badge(badge);
        boolean wasBeside = false;
        for (int width = 120; width <= 480; width += 20) {
            line.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(width), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            line.layout(0, 0, line.getMeasuredWidth(), line.getMeasuredHeight());
            boolean beside = badgeSitsWhole(width + " dp", line, badge);
            // A narrow 120 dp line stacks them, a wide 480 dp one has room for both, and widening never stacks them again.
            if (width == 120) assertFalse(beside);
            if (width == 480) assertTrue(beside);
            assertFalse(width + " dp stacked again", wasBeside && !beside);
            wasBeside = beside;
        }
        // Narrowing it again puts the badge back under the title at the line's start, not indented by the old gap.
        line.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(120), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        line.layout(0, 0, line.getMeasuredWidth(), line.getMeasuredHeight());
        assertFalse(badgeSitsWhole("120 dp again", line, badge));
        assertEquals(0, badge.getLeft());
        // Large text keeps its own layout: the badge always under the title, at the line's start.
        RuntimeEnvironment.setFontScale(1.5f);
        SettingsUi large = new SettingsUi(RuntimeEnvironment.getApplication(), false);
        SettingsUi.TitleLine stacked = large.titleLine();
        stacked.addView(large.text("Landscape", 16, large.text, true), new android.widget.LinearLayout.LayoutParams(-2, -2));
        TextView stackedBadge = large.text("Experimental", 11, large.warning, false);
        stacked.badge(stackedBadge);
        stacked.measure(View.MeasureSpec.makeMeasureSpec(large.dp(480), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        stacked.layout(0, 0, stacked.getMeasuredWidth(), stacked.getMeasuredHeight());
        assertFalse(badgeSitsWhole("large text", stacked, stackedBadge));
        assertEquals(0, stackedBadge.getLeft());
    }

    /** Asserts the badge reads as one whole line, beside a one-line title or under the title; true when beside. */
    private static boolean badgeSitsWhole(String what, SettingsUi.TitleLine line, TextView badge) {
        TextView title = (TextView) line.getChildAt(0);
        assertEquals(what, 1, badge.getLayout().getLineCount());
        assertTrue(what + " badge cut to " + badge.getWidth() + " px",
            badge.getWidth() >= badge.getPaddingLeft() + badge.getPaddingRight() + badge.getLayout().getLineWidth(0));
        assertTrue(what + " badge spills past its line", badge.getRight() <= line.getWidth());
        if (line.sideBySide()) {
            assertEquals(what, 1, title.getLayout().getLineCount());
            // Beside it, the badge keeps an 8 dp gap from the title, even on a line that was stacked before.
            int gap = (int) (8 * line.getResources().getDisplayMetrics().density);
            assertTrue(what + " badge " + (badge.getLeft() - title.getRight()) + " px from its title",
                badge.getLeft() - title.getRight() >= gap);
            return true;
        }
        assertTrue(what, badge.getTop() >= title.getBottom());
        return false;
    }
}

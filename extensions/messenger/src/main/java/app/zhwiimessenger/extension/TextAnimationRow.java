package app.zhwiimessenger.extension;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Under Text animation: how thick the gliding cursor is, how bright, its color, and whether typing fast builds a combo. A slider
 * sets the thickness, a strip of dots sets the color, the first of them meaning the theme's own accent, and a switch
 * turns the combo on or off. All save at once and show on the next thing typed.
 */
final class TextAnimationRow {
    private final SettingsActivity page;
    private final List<View> swatches = new ArrayList<>();
    private final List<Integer> swatchColors = new ArrayList<>();
    private TextView widthLabel;
    private TextView brightLabel;

    TextAnimationRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        SettingsUi ui = page.ui;
        SettingsText text = page.text;
        ui.add(content, ui.text(text.get("text_animation_width"), 14, ui.text, true), 12);
        widthLabel = ui.text("", 13, ui.muted, false);
        ui.add(content, widthLabel, 2);
        SeekBar bar = new SeekBar(page);
        bar.setTag("text_animation_width_bar");
        bar.setContentDescription(text.get("text_animation_width"));
        bar.setMax(TextAnimation.WIDTH_MAX - TextAnimation.WIDTH_MIN);
        bar.setProgress(TextAnimation.widthSteps() - TextAnimation.WIDTH_MIN);
        showWidth(TextAnimation.widthSteps());
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
                int steps = TextAnimation.WIDTH_MIN + progress;
                showWidth(steps);
                if (fromUser && Settings.preferences != null) Settings.preferences.edit().putInt(TextAnimation.WIDTH, steps).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seek) {}
            @Override public void onStopTrackingTouch(SeekBar seek) {}
        });
        ui.add(content, bar, 2);

        ui.add(content, ui.text(text.get("text_animation_brightness"), 14, ui.text, true), 12);
        brightLabel = ui.text("", 13, ui.muted, false);
        ui.add(content, brightLabel, 2);
        SeekBar glow = new SeekBar(page);
        glow.setTag("text_animation_brightness_bar");
        glow.setContentDescription(text.get("text_animation_brightness"));
        glow.setMax(TextAnimation.BRIGHTNESS_MAX - TextAnimation.BRIGHTNESS_MIN);
        glow.setProgress(TextAnimation.brightness() - TextAnimation.BRIGHTNESS_MIN);
        showBrightness(TextAnimation.brightness());
        glow.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
                int percent = TextAnimation.BRIGHTNESS_MIN + progress;
                showBrightness(percent);
                if (fromUser && Settings.preferences != null) Settings.preferences.edit().putInt(TextAnimation.BRIGHTNESS, percent).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seek) {}
            @Override public void onStopTrackingTouch(SeekBar seek) {}
        });
        ui.add(content, glow, 2);

        ui.add(content, ui.text(text.get("text_animation_color"), 14, ui.text, true), 12);
        LinearLayout row = ui.row();
        swatches.clear();
        swatchColors.clear();
        addSwatch(row, null, text.get("text_animation_color_own"));
        addSwatch(row, 0xFFFFFFFF, text.get("home_header_color_white"));
        for (int i = 0; i < ThemeColors.ACCENTS.length; i++)
            addSwatch(row, ThemeColors.ACCENTS[i], text.get("theme_accent_" + ThemeColors.ACCENT_NAMES[i]));
        HorizontalScrollView strip = new HorizontalScrollView(page);
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(row);
        ui.add(content, strip, 2);
        ((LinearLayout.LayoutParams) strip.getLayoutParams()).setMarginStart(-ui.dp(ThemeColors.DOT_INSET));
        showColor();

        LinearLayout line = ui.row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(ui.text(text.get("text_animation_combo"), 14, ui.text, true), new LinearLayout.LayoutParams(0, -2, 1));
        Switch combo = ui.toggle(TextAnimation.COMBO, text.get("text_animation_combo"), text.get("text_animation_combo_help"),
                TextAnimation.comboOn());
        combo.setOnCheckedChangeListener((button, checked) -> {
            if (Settings.preferences != null) Settings.preferences.edit().putBoolean(TextAnimation.COMBO, checked).apply();
        });
        line.addView(combo, new LinearLayout.LayoutParams(ui.dp(48), -2));
        ui.add(content, line, 12);
        ui.add(content, ui.text(text.get("text_animation_combo_help"), 13, ui.muted, false), 2);
    }

    private void showWidth(int steps) {
        if (widthLabel == null) return;
        widthLabel.setText(page.text.get("text_animation_width_value", String.format(java.util.Locale.ROOT, "%.1f", steps * 0.5f)));
    }

    private void showBrightness(int percent) {
        if (brightLabel == null) return;
        brightLabel.setText(page.text.get("text_animation_brightness_value", percent));
    }

    private void addSwatch(LinearLayout row, Integer color, String name) {
        SettingsUi ui = page.ui;
        View swatch = new View(page);
        swatch.setTag(color == null ? TextAnimation.COLOR + "_own" : String.format("%s_%06X", TextAnimation.COLOR, color & 0xFFFFFF));
        swatch.setContentDescription(name);
        swatch.setOnClickListener(view -> pickColor(color));
        int size = ui.dp(36 + 2 * ThemeColors.DOT_INSET);
        row.addView(swatch, new LinearLayout.LayoutParams(size, size));
        swatches.add(swatch);
        swatchColors.add(color);
    }

    private void pickColor(Integer color) {
        if (Settings.preferences == null) return;
        android.content.SharedPreferences.Editor edit = Settings.preferences.edit();
        if (color == null) edit.remove(TextAnimation.COLOR);
        else edit.putInt(TextAnimation.COLOR, color | 0xFF000000);
        edit.apply();
        showColor();
    }

    private void showColor() {
        SettingsUi ui = page.ui;
        Integer picked = TextAnimation.pickedColor();
        for (int i = 0; i < swatches.size(); i++) {
            Integer color = swatchColors.get(i);
            boolean on = Objects.equals(color, picked);
            GradientDrawable dot = ui.shape(color == null ? HomeHeader.MESSENGER_BLUE : color, 0, 10);
            if (color == null) {
                dot.setOrientation(GradientDrawable.Orientation.TL_BR);
                dot.setColors(new int[] {HomeHeader.MESSENGER_BLUE, 0xFF7B61FF, 0xFFE1306C});
            }
            dot.setStroke(ui.dp(on ? 3 : 1), on ? ui.text : ui.line);
            swatches.get(i).setBackground(new InsetDrawable(
                new RippleDrawable(ColorStateList.valueOf(ui.ripple), dot, null), ui.dp(ThemeColors.DOT_INSET)));
            swatches.get(i).setSelected(on);
        }
    }
}

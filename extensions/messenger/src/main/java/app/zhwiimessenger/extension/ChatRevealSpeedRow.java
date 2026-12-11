package app.zhwiimessenger.extension;

import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.text.DecimalFormat;

/** Under Chat Reveal: a slider for the animation's speed, from 0.25× to 5×, and a way back to 1×. Saves at once. */
final class ChatRevealSpeedRow {
    private final SettingsActivity page;
    private TextView value;
    private SeekBar bar;

    ChatRevealSpeedRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        SettingsUi ui = page.ui;
        SettingsText text = page.text;
        ui.add(content, ui.text(text.get("chat_reveal_speed"), 14, ui.text, true), 12);
        value = ui.text("", 13, ui.muted, false);
        ui.add(content, value, 2);
        bar = new SeekBar(page);
        bar.setTag("chat_reveal_speed_bar");
        bar.setContentDescription(text.get("chat_reveal_speed"));
        bar.setMinimumHeight(ui.dp(48));
        bar.setMax((ChatReveal.SPEED_MAX - ChatReveal.SPEED_MIN) / ChatReveal.SPEED_STEP);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
                int percent = ChatReveal.SPEED_MIN + progress * ChatReveal.SPEED_STEP;
                show(percent);
                if (fromUser) save(percent);
            }
            @Override public void onStartTrackingTouch(SeekBar seek) {}
            @Override public void onStopTrackingTouch(SeekBar seek) {}
        });
        ui.add(content, bar, 2);
        Button reset = ui.button(text.get("chat_reveal_speed_reset"));
        reset.setTag("chat_reveal_speed_reset");
        reset.setOnClickListener(clicked -> {
            save(ChatReveal.SPEED_USUAL);
            fill();
        });
        ui.add(content, reset, 4);
        ui.add(content, ui.text(text.get("chat_reveal_speed_help"), 13, ui.muted, false), 8);
        fill();
    }

    private void fill() {
        int percent = ChatReveal.speed();
        bar.setProgress((percent - ChatReveal.SPEED_MIN) / ChatReveal.SPEED_STEP);
        show(percent);
    }

    private void show(int percent) {
        value.setText(page.text.get("chat_reveal_speed_value", new DecimalFormat("0.##").format(percent / 100.0)));
    }

    private void save(int percent) {
        if (Settings.preferences != null) Settings.preferences.edit().putInt(ChatReveal.SPEED, percent).apply();
    }
}

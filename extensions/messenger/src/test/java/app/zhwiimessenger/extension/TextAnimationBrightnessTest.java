package app.zhwiimessenger.extension;

import android.content.SharedPreferences;
import android.graphics.Color;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 36})
public class TextAnimationBrightnessTest {
    private SharedPreferences saved;

    @Before public void setUp() {
        saved = Settings.preferences;
        Settings.preferences = RuntimeEnvironment.getApplication().getSharedPreferences("brightness", 0);
        Settings.preferences.edit().clear().commit();
    }

    @After public void tearDown() {
        Settings.preferences = saved;
    }

    private void set(int percent) {
        Settings.preferences.edit().putInt(TextAnimation.BRIGHTNESS, percent).commit();
    }

    @Test public void defaultLeavesTheColorAlone() {
        assertEquals(100, TextAnimation.brightness());
        assertEquals(0xFF0084FF, TextAnimation.bright(0xFF0084FF));
    }

    @Test public void underOneHundredFades() {
        set(50);
        assertEquals(0x80, Color.alpha(TextAnimation.bright(0xFF0084FF)));
    }

    @Test public void overOneHundredTurnsPaler() {
        set(150);
        int lit = TextAnimation.bright(0xFF000000);
        assertTrue(Color.red(lit) > 100);
        assertEquals(0xFF, Color.alpha(lit));
    }

    @Test public void savedValueStaysInRange() {
        set(5);
        assertEquals(TextAnimation.BRIGHTNESS_MIN, TextAnimation.brightness());
        set(900);
        assertEquals(TextAnimation.BRIGHTNESS_MAX, TextAnimation.brightness());
    }
}

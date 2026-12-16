package app.zhwiimessenger.extension;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 36})
public class TextAnimationComboTest {
    @Test public void firstKeyStartsAtOne() {
        assertEquals(1, TextAnimation.nextCombo(0, 0, 5_000));
    }

    @Test public void aKeyInsideTheWindowCarriesTheComboOn() {
        assertEquals(5, TextAnimation.nextCombo(4, 1_000, 1_000 + TextAnimation.COMBO_WINDOW_MS));
    }

    @Test public void aKeyAfterTheWindowStartsAgain() {
        assertEquals(1, TextAnimation.nextCombo(40, 1_000, 1_001 + TextAnimation.COMBO_WINDOW_MS));
    }

    @Test public void aClockThatWentBackStartsAgain() {
        assertEquals(1, TextAnimation.nextCombo(7, 9_000, 8_000));
    }

    @Test public void deletingTakesOffOnePerLetterAndStopsAtZero() {
        assertEquals(7, TextAnimation.shrunk(8, 1));
        assertEquals(5, TextAnimation.shrunk(8, 3));
        assertEquals(0, TextAnimation.shrunk(2, 9));
        assertEquals(4, TextAnimation.shrunk(4, 0));
        assertEquals(4, TextAnimation.shrunk(4, -2));
    }

    @Test public void countShowsFromTheSecondKey() {
        assertEquals(2, TextAnimation.COMBO_MIN_SHOW);
    }

    @Test public void levelsStartAtTheirKeys() {
        assertEquals(0, TextAnimation.tier(0));
        assertEquals(0, TextAnimation.tier(1));
        assertEquals(1, TextAnimation.tier(2));
        assertEquals(1, TextAnimation.tier(4));
        assertEquals(2, TextAnimation.tier(5));
        assertEquals(3, TextAnimation.tier(10));
        assertEquals(4, TextAnimation.tier(20));
        assertEquals(5, TextAnimation.tier(40));
        assertEquals(5, TextAnimation.tier(5000));
    }

    @Test public void colorsStepUpAndKeepTheCursorsOwnAtTheFirstLevel() {
        int own = 0xFF0084FF;
        assertEquals(own, TextAnimation.comboColor(1, own, 0));
        assertEquals(0xFFFFB300, TextAnimation.comboColor(2, own, 0));
        assertEquals(0xFFFF6D00, TextAnimation.comboColor(3, own, 0));
        assertEquals(0xFFFF2D75, TextAnimation.comboColor(4, own, 0));
    }

    @Test public void alphaScalesAndStaysInRange() {
        assertEquals(0x80, android.graphics.Color.alpha(TextAnimation.withAlpha(0xFFFF0000, 0.5f)));
        assertEquals(0xFF, android.graphics.Color.alpha(TextAnimation.withAlpha(0xFFFF0000, 3f)));
        assertEquals(0, android.graphics.Color.alpha(TextAnimation.withAlpha(0xFFFF0000, -1f)));
    }
}

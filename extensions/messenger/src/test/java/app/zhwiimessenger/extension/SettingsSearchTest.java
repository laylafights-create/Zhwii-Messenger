package app.zhwiimessenger.extension;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SettingsSearchTest {
    @Test public void everyWordHasToMatchSomewhereInAnyOrderWithAccentsAndCaseIgnored() {
        List<String> terms = SettingsSearch.terms("  receipts   READ ");
        assertEquals(List.of("receipts", "read"), terms);
        assertTrue(SettingsSearch.matches(terms, "Hide read receipts"));
        // The words can come from different texts of the same row.
        assertTrue(SettingsSearch.matches(terms, "Hide read", "Opening a chat no longer sends receipts"));
        assertFalse(SettingsSearch.matches(terms, "Hide read", "Opening a chat"));
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("cafe"), "Café"));
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("CAFÉ"), "cafe"));
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("ubersetzen"), "Übersetzen"));
    }

    @Test public void anAccentedWordKeepsItsAccentsAgainstAccentedText() {
        List<String> typed = SettingsSearch.terms("ảnh");
        assertTrue(SettingsSearch.matches(typed, "Gửi ảnh gốc"));
        // Words that only look like it once the accents are gone no longer count.
        assertFalse(SettingsSearch.matches(typed, "Mở chat nhanh hơn"));
        assertFalse(SettingsSearch.matches(typed, "Tính năng mạnh"));
        // Without accents it stays loose, so a phone with no Vietnamese keyboard still finds things.
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("anh"), "Gửi ảnh gốc"));
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("anh"), "Mở chat nhanh hơn"));
        // A decomposed "ả" (a + combining hook) typed by some keyboards is the same letter.
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("a\u0309nh"), "Gửi ảnh gốc"));
        // đ is its own letter to Java's normalizer, so it needs its own rule.
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("dong"), "Đóng cuộc gọi"));
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("đóng"), "Đóng cuộc gọi"));
        assertFalse(SettingsSearch.matches(SettingsSearch.terms("đóng"), "Dóng cuộc gọi"));
        // English text has no accents to keep, so an accented word still finds it.
        assertTrue(SettingsSearch.matches(SettingsSearch.terms("café"), "Hide the cafe"));
    }

    @Test public void aMissingTextAddsNothing() {
        assertFalse(SettingsSearch.matches(SettingsSearch.terms("null"), "Title", null));
        assertFalse(SettingsSearch.matches(SettingsSearch.terms("x"), (CharSequence[]) null));
        assertEquals("", SettingsSearch.normalized(null));
    }

    @Test public void aBlankQueryMatchesEverything() {
        assertEquals(List.of(), SettingsSearch.terms("   "));
        assertEquals(List.of(), SettingsSearch.terms(null));
        assertTrue(SettingsSearch.matches(List.of(), "anything"));
        assertTrue(SettingsSearch.matches(List.of()));
    }
}

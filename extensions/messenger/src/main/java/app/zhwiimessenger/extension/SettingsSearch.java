package app.zhwiimessenger.extension;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * How Find a control matches a row: every word typed has to appear somewhere in the row's texts, in any order, with
 * accents and case ignored. "cafe" finds "Café", and "receipts read" finds "Hide read receipts". Kept apart from the
 * screen so the matching can be tested without one.
 */
final class SettingsSearch {
    private SettingsSearch() { }

    /** Text as the search compares it: accents taken off, lower case in no particular language. */
    static String normalized(CharSequence value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
            .replace('\u0111', 'd');
    }

    /** Text lower-cased with its accents kept, in one composed form so a typed "ả" equals a stored "ả". */
    private static String accented(CharSequence value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /** The words of [query], lower case with their accents kept (matches decides how strictly to use them). None for a blank query. */
    static List<String> terms(CharSequence query) {
        String text = accented(query).trim();
        if (text.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(Arrays.asList(text.split("\\s+")));
    }

    /** Whether every word of [terms] is in one of [texts]. No words asks for nothing, so it matches. A null text adds nothing. */
    static boolean matches(List<String> terms, CharSequence... texts) {
        if (terms.isEmpty()) return true;
        int count = texts == null ? 0 : texts.length;
        String[] normalized = new String[count];
        String[] kept = new String[count];
        for (int i = 0; i < count; i++) {
            normalized[i] = normalized(texts[i]);
            kept[i] = accented(texts[i]);
        }
        for (String term : terms) {
            boolean found = false;
            for (int i = 0; i < count && !found; i++) found = textHas(normalized[i], kept[i], term);
            if (!found) return false;
        }
        return true;
    }

    /**
     * Without accents a word is found loosely ("anh" is in "ảnh" and in "nhanh"). With them it has to be found as typed
     * in any text that has accents of its own, so "ảnh" no longer matches every "nhanh", "mạnh" and "hành" in a
     * Vietnamese description. A text with no accents at all, like the English words, still matches loosely, so "CAFÉ"
     * finds "cafe".
     */
    private static boolean textHas(String normalized, String kept, String term) {
        if (!normalized.contains(normalizedTerm(term))) return false;
        boolean termAccented = !accented(term).equals(normalizedTerm(term));
        boolean textAccented = !kept.equals(normalized);
        return !termAccented || !textAccented || kept.contains(accented(term));
    }

    private static String normalizedTerm(String term) {
        return normalized(term);
    }
}

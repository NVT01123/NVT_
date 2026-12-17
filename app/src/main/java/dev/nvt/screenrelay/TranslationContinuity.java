package dev.nvt.screenrelay;

import java.text.Normalizer;
import java.util.Objects;
import java.util.regex.Pattern;

final class TranslationContinuity {
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");

    private TranslationContinuity() {}

    static String normalize(String input) {
        String nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
                .replace("\u200b", "").replace("\ufeff", "");
        String spaced = SPACES.matcher(nfc).replaceAll(" ").strip();
        if (spaced.indexOf(' ') < 0) return spaced;
        StringBuilder out = new StringBuilder(spaced.length());
        for (int i = 0; i < spaced.length(); i++) {
            char c = spaced.charAt(i);
            if (c == ' ' && Character.UnicodeScript.of(spaced.codePointBefore(i)) == Character.UnicodeScript.HAN
                    && Character.UnicodeScript.of(spaced.codePointAt(i + 1)) == Character.UnicodeScript.HAN) {
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    // A wider box can absorb an adjacent button. Allow more jitter vertically
    // (ascenders, badges, underline), but keep the horizontal tolerance tight.
    static boolean withinLine(int left, int top, int right, int bottom,
            int newLeft, int newTop, int newRight, int newBottom) {
        int height = bottom - top;
        int dx = Math.max(3, Math.round(height * 0.18f));
        int dy = Math.max(3, Math.round(height * 0.4f));
        return newLeft >= left - dx && newRight <= right + dx
                && newTop >= top - dy && newBottom <= bottom + dy
                && Math.min(newBottom, bottom) - Math.max(newTop, top)
                        >= Math.min(height, newBottom - newTop) * 0.6f;
    }

    static boolean near(int left, int top, int right, int bottom,
            int oldLeft, int oldTop, int oldRight, int oldBottom) {
        int height = Math.min(bottom - top, oldBottom - oldTop);
        int tolerance = Math.max(3, Math.min(12, Math.round(height * 0.25f)));
        return Math.max(left, oldLeft) < Math.min(right, oldRight)
                && Math.max(top, oldTop) < Math.min(bottom, oldBottom)
                && Math.abs(left - oldLeft) <= tolerance && Math.abs(right - oldRight) <= tolerance
                && Math.abs(top - oldTop) <= tolerance && Math.abs(bottom - oldBottom) <= tolerance;
    }

    static boolean reuse(String source, String target, String previousTarget,
            TranslationContext.Topic topic, TranslationContext.Topic previousTopic, boolean samePage) {
        if (!target.equals(previousTarget)) return false;
        // Losing a heading during a crop or scroll is not evidence of a new meaning.
        if (samePage && topic == TranslationContext.Topic.GENERAL) return true;
        return topic == previousTopic || Objects.equals(TranslationContext.label(source, target, topic),
                TranslationContext.label(source, target, previousTopic));
    }
}

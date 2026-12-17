package dev.nvt.screenrelay;

import java.util.ArrayList;
import java.util.List;

/** Recover gaps even when OCR reports one element or its word boxes touch. */
final class RowInk {
    record Span(int left, int right) {
        int width() { return right - left; }
    }

    private RowInk() {}

    static List<Span> spans(int[] pixels, int width, int height) {
        // Look for horizontal edges on multiple scanlines. A solid background,
        // a gentle gradient and a horizontal divider all have few such edges.
        int minHits = Math.max(2, height / 12);
        int first = -1, last = -1;
        int minY = height, maxY = -1;
        int[] hits = new int[width];
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 1; x < width; x++) {
                if (ScreenChangeDetector.difference(pixels[row + x], pixels[row + x - 1]) >= 32) {
                    hits[x]++;
                    minY = Math.min(minY, y);
                    maxY = y;
                }
            }
        }
        int inkHeight = maxY - minY + 1;
        if (inkHeight < height / 2) return List.of();
        int gap = Math.max(5, Math.round(Math.max(inkHeight, height * 0.75f) * 0.86f));
        List<Span> spans = new ArrayList<>();
        for (int x = 1; x < width; x++) {
            if (hits[x] < minHits) continue;
            if (first < 0) {
                first = x;
            } else if (x - last >= gap) {
                spans.add(new Span(first, last));
                first = x;
            }
            last = x;
        }
        if (spans.isEmpty()) return List.of();
        spans.add(new Span(first, last));
        for (Span span : spans) {
            if (span.width() < inkHeight * 0.16f) return List.of();
        }
        return spans;
    }

    // Use identical ink bounds when OCR alternates between one and several boxes.
    static List<TextRow.Part> resolve(String text, float[] advances, List<Span> spans,
            int origin, int top, int bottom, List<TextRow.Part> ocr) {
        List<String> labels = labels(text, advances, spans);
        if (labels.isEmpty() || labels.size() < ocr.size()) return ocr;
        List<TextRow.Part> parts = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            Span span = spans.get(i);
            int left = origin + span.left() - 1;
            int right = origin + span.right() + 1;
            String language = "";
            if (ocr.size() == labels.size()) {
                TextRow.Part word = ocr.get(i);
                if (!labels.get(i).equals(word.text()) || left >= word.right() || right <= word.left()) {
                    return ocr;
                }
                language = word.language();
            }
            parts.add(new TextRow.Part(left, top, right, bottom, labels.get(i), language));
        }
        return parts;
    }

    // Align the measured text advances with the visible groups. Never guess
    // a cut inside an ordinary word, or split a surrogate or combining sequence.
    static List<String> labels(String text, float[] advances, List<Span> spans) {
        if (spans.size() < 2 || text.isEmpty()) return List.of();
        float[] prefix = new float[text.length() + 1];
        for (int i = 0; i < text.length(); i++) {
            prefix[i + 1] = prefix[i] + (space(text.charAt(i)) ? 0 : advances[i]);
        }
        int total = 0;
        for (Span span : spans) total += span.width();
        if (total <= 0 || prefix[text.length()] <= 0) return List.of();
        float scale = total / prefix[text.length()];
        List<String> result = new ArrayList<>();
        int start = 0, target = 0;
        for (int n = 0; n < spans.size(); n++) {
            int width = spans.get(n).width();
            target += width;
            int end = text.length();
            if (n + 1 < spans.size()) {
                float best = Float.MAX_VALUE;
                for (int i = start + 1; i < text.length(); i++) {
                    int a = text.codePointBefore(i), b = text.codePointAt(i);
                    if (space(a) || Character.isLowSurrogate(text.charAt(i))) continue;
                    if (!space(b) && !han(a) && !han(b)
                            && !(Character.isLowerCase(a) && Character.isUpperCase(b))) continue;
                    if (!space(b) && !Character.isLetterOrDigit(b)) continue;
                    float error = Math.abs(prefix[i] * scale - target);
                    if (error < best) {
                        best = error;
                        end = i;
                    }
                }
                if (end == text.length()) return List.of();
            }
            float predicted = (prefix[end] - prefix[start]) * scale;
            if (Math.abs(predicted - width) > Math.max(3, width * 0.28f)) return List.of();
            result.add(text.substring(start, end));
            start = end;
            while (start < text.length() && space(text.charAt(start))) start++;
            if (start == text.length() && n + 1 < spans.size()) return List.of();
        }
        return result;
    }

    private static boolean han(int code) {
        return Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN;
    }

    private static boolean space(int code) {
        return Character.isWhitespace(code) || Character.isSpaceChar(code);
    }
}

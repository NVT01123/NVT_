package dev.nvt.screenrelay;

import java.util.ArrayList;
import java.util.List;

/** Horizontal OCR geometry. A single OCR line can contain several independent controls. */
final class TextRow {
    record Part(int left, int top, int right, int bottom, String text, String language) {}

    private TextRow() {}

    // Return no parts when the original row should be used verbatim.
    static List<Part> split(String source, int height, List<Part> parts) {
        if (parts.size() < 2 || height <= 0) return List.of();
        List<Part> labels = new ArrayList<>();
        Part first = parts.get(0);
        int left = first.left(), right = first.right(), top = first.top(), bottom = first.bottom();
        int start = 0, end = 0;
        String language = first.language();
        for (Part part : parts) {
            if (part.right() <= part.left() || part.bottom() <= part.top() || part.text().isBlank()) {
                return List.of();
            }
            int pos = source.indexOf(part.text(), end);
            // Keep punctuation, spaces within labels and original script boundaries.
            if (pos < 0 || !source.substring(end, pos).isBlank()) return List.of();
            int gap = part.left() - right;
            int textHeight = Math.min(height, Math.max(bottom - top, part.bottom() - part.top()));
            if (gap >= Math.max(5, textHeight * 0.95f)) {
                labels.add(new Part(left, top, right, bottom, source.substring(start, end).strip(), language));
                start = pos;
                left = part.left();
                top = part.top();
                bottom = part.bottom();
                language = part.language();
            }
            if (part.left() < left && !labels.isEmpty()) return List.of();
            left = Math.min(left, part.left());
            top = Math.min(top, part.top());
            right = Math.max(right, part.right());
            bottom = Math.max(bottom, part.bottom());
            end = pos + part.text().length();
        }
        if (labels.isEmpty() || !source.substring(end).isBlank()) return List.of();
        labels.add(new Part(left, top, right, bottom, source.substring(start, end).strip(), language));
        return labels;
    }
}

package dev.nvt.screenrelay;

final class TextGeometry {
    private TextGeometry() {}

    // Use OCR pixels relative to line height so the thresholds follow display scaling.
    static boolean continues(int left, int right, int bottom, int height,
            int nextLeft, int nextRight, int nextTop, int nextHeight) {
        int small = Math.min(height, nextHeight);
        int large = Math.max(height, nextHeight);
        int gap = nextTop - bottom;
        if (small <= 0 || large > small * 1.45f || gap < -small * 0.3f || gap > large * 0.9f) {
            return false;
        }
        int overlap = Math.min(right, nextRight) - Math.max(left, nextLeft);
        int narrow = Math.min(right - left, nextRight - nextLeft);
        return overlap * 2 >= narrow && (Math.abs(left - nextLeft) <= large * 1.5f
                || Math.abs(right - nextRight) <= large
                || Math.abs(left + right - nextLeft - nextRight) <= large);
    }
}

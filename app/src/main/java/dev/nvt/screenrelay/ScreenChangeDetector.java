package dev.nvt.screenrelay;

final class ScreenChangeDetector {
    private static final long SETTLE_MS = 140;
    static final int WIDTH = 64;
    static final int HEIGHT = 96;

    record Region(int left, int top, int right, int bottom) {
        boolean local() {
            return (right - left) * (bottom - top) * 3 < WIDTH * HEIGHT;
        }
    }

    private int[] reference;
    private int[] candidate;
    private long candidateSince;

    void reset() {
        reference = null;
        candidate = null;
    }

    long nextConfirmationAt() {
        return candidate == null ? Long.MAX_VALUE : candidateSince + SETTLE_MS;
    }

    Region settledChange(int[] pixels, long now) {
        if (reference == null) {
            reference = pixels;
            return null;
        }
        if (similar(reference, pixels)) {
            candidate = null;
            return null;
        }
        if (candidate != null && similar(candidate, pixels)) {
            if (now >= nextConfirmationAt()) {
                Region change = changedRegion(reference, pixels);
                if (change == null) {
                    candidate = null;
                }
                return change;
            }
            return null;
        }
        candidate = pixels;
        candidateSince = now;
        return null;
    }

    void updateRegion(int[] pixels, Region region) {
        for (int y = region.top(); y < region.bottom(); y++) {
            int offset = y * WIDTH + region.left();
            System.arraycopy(pixels, offset, reference, offset, region.right() - region.left());
        }
        candidate = null;
    }

    static Region changedRegion(int[] first, int[] second) {
        int left = WIDTH;
        int top = HEIGHT;
        int right = 0;
        int bottom = 0;
        int count = 0;
        // A single noisy pixel should not turn an otherwise local change into a page refresh.
        int[] cells = new int[8 * 12];
        for (int i = 0; i < first.length; i++) {
            if (difference(first[i], second[i]) > 7) {
                cells[i / WIDTH / 8 * 8 + i % WIDTH / 8]++;
            }
        }
        for (int i = 0; i < first.length; i++) {
            int x = i % WIDTH;
            int y = i / WIDTH;
            if (cells[y / 8 * 8 + x / 8] >= 3 && difference(first[i], second[i]) > 7) {
                left = Math.min(left, x);
                top = Math.min(top, y);
                right = Math.max(right, x + 1);
                bottom = Math.max(bottom, y + 1);
                count++;
            }
        }
        return count == 0 ? null : new Region(left, top, right, bottom);
    }

    static boolean isWideChange(int[] first, int[] second, Region excluded) {
        int[] remaining = second.clone();
        for (int y = excluded.top(); y < excluded.bottom(); y++) {
            int offset = y * WIDTH + excluded.left();
            System.arraycopy(first, offset, remaining, offset, excluded.right() - excluded.left());
        }
        Region outside = changedRegion(first, remaining);
        return outside != null && !outside.local();
    }

    static boolean changedInside(int[] first, int[] second, Region region) {
        int largeChanges = 0;
        int subtleChanges = 0;
        for (int y = region.top(); y < region.bottom(); y++) {
            for (int x = region.left(); x < region.right(); x++) {
                int index = y * WIDTH + x;
                int delta = difference(first[index], second[index]);
                if ((delta > 20 && ++largeChanges > 20) || (delta > 7 && ++subtleChanges > 54)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean similar(int[] first, int[] second) {
        int largeChanges = 0;
        int subtleChanges = 0;
        for (int i = 0; i < first.length; i++) {
            int delta = difference(first[i], second[i]);
            if (delta > 20 && ++largeChanges > 20) {
                return false;
            }
            // Translucent captions attenuate changes in the content behind them.
            if (delta > 7 && ++subtleChanges > 54) {
                return false;
            }
        }
        return true;
    }

    private static int difference(int a, int b) {
        int red = Math.abs((a >> 16 & 255) - (b >> 16 & 255));
        int green = Math.abs((a >> 8 & 255) - (b >> 8 & 255));
        int blue = Math.abs((a & 255) - (b & 255));
        return Math.max(red, Math.max(green, blue));
    }
}

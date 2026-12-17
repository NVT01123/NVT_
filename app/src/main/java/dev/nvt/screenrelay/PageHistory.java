package dev.nvt.screenrelay;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/** Session-only results. Keep tile signatures and text, never a Bitmap or raw pixels. */
final class PageHistory<T> {
    private static final int TILE = 24;
    private static final int LIMIT = 6;
    private final ArrayDeque<Page<T>> pages = new ArrayDeque<>();

    interface Rows {
        void read(int y, int height, int[] buffer);
    }

    record Band(int top, int bottom) {}

    record Key(String target, int width, int height, long[] tiles) {
        static Key read(String target, int width, int height, Rows image) {
            int columns = (width + TILE - 1) / TILE;
            long[] tiles = new long[columns * ((height + TILE - 1) / TILE)];
            int[] strip = new int[width * TILE];
            for (int y = 0; y < height; y += TILE) {
                int rows = Math.min(TILE, height - y);
                image.read(y, rows, strip);
                for (int x = 0; x < width; x += TILE) {
                    long hash = 0xcbf29ce484222325L;
                    int end = Math.min(width, x + TILE);
                    for (int row = 0; row < rows; row++) {
                        int offset = row * width;
                        for (int i = x; i < end; i++) {
                            hash = (hash ^ strip[offset + i]) * 0x100000001b3L;
                        }
                    }
                    tiles[y / TILE * columns + x / TILE] = hash;
                }
            }
            return new Key(target, width, height, tiles);
        }

        private boolean compatible(Key other) {
            return target.equals(other.target) && width == other.width && height == other.height;
        }

        boolean identical(Key other) {
            return compatible(other) && Arrays.equals(tiles, other.tiles);
        }

        // When only a search prompt or banner has rotated between activations,
        // the rest of the screen can bypass recognition entirely.
        Band changedBand(Key other) {
            if (!compatible(other)) return null;
            int first = Arrays.mismatch(tiles, other.tiles);
            if (first < 0) return null;
            int last = tiles.length - 1;
            while (tiles[last] == other.tiles[last]) last--;
            int columns = (width + TILE - 1) / TILE;
            int top = Math.max(0, (first / columns - 1) * TILE);
            int bottom = Math.min(height, (last / columns + 2) * TILE);
            return (bottom - top) * 3 <= height ? new Band(top, bottom) : null;
        }

        boolean unchanged(Key other, int left, int top, int right, int bottom) {
            if (!compatible(other) || left < 0 || top < 0 || right > width || bottom > height
                    || left >= right || top >= bottom) return false;
            int columns = (width + TILE - 1) / TILE;
            for (int row = top / TILE; row <= (bottom - 1) / TILE; row++) {
                for (int col = left / TILE; col <= (right - 1) / TILE; col++) {
                    int index = row * columns + col;
                    if (tiles[index] != other.tiles[index]) return false;
                }
            }
            return true;
        }
    }

    record Page<T>(Key key, List<T> blocks) {}

    void remember(Key key, List<T> blocks) {
        if (blocks.isEmpty()) return;
        pages.removeIf(page -> key.identical(page.key()));
        pages.addFirst(new Page<>(key, List.copyOf(blocks)));
        if (pages.size() > LIMIT) pages.removeLast();
    }

    Page<T> closest(Key key) {
        Page<T> best = null;
        // A fixed header can be the only shared part of two pages.
        // Callers must still verify every tile in each candidate region.
        int bestScore = 0;
        for (Page<T> page : pages) {
            if (!key.compatible(page.key)) continue;
            int score = 0;
            for (int i = 0; i < key.tiles.length; i++) {
                if (key.tiles[i] == page.key.tiles[i]) score++;
            }
            if (score > bestScore) {
                best = page;
                bestScore = score;
                if (score == key.tiles.length) break;
            }
        }
        return best;
    }

    void clear() {
        pages.clear();
    }
}

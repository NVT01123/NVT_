package dev.nvt.screenrelay;

import android.graphics.Rect;

final class ToolbarPosition {
    private float horizontal = 0.5f;
    private float vertical = 1f;

    Rect resolve(Rect safe, int width, int height) {
        int availableX = Math.max(0, safe.width() - width);
        int availableY = Math.max(0, safe.height() - height);
        int x = safe.left + Math.round(horizontal * availableX);
        int y = safe.top + Math.round(vertical * availableY);
        return new Rect(x, y, x + width, y + height);
    }

    static Rect placeMenu(Rect safe, Rect toolbar, int buttonOffset, int width, int height, int gap) {
        int x = Math.max(safe.left, Math.min(toolbar.left + buttonOffset, safe.right - width));
        int above = toolbar.top - gap - height;
        int below = toolbar.bottom + gap;
        int y = above >= safe.top || toolbar.top - safe.top > safe.bottom - toolbar.bottom
                ? above : below;
        y = Math.max(safe.top, Math.min(y, safe.bottom - height));
        return new Rect(x, y, x + width, y + height);
    }

    void move(Rect safe, int width, int height, float dx, float dy) {
        horizontal = shift(horizontal, dx, safe.width() - width);
        vertical = shift(vertical, dy, safe.height() - height);
    }

    private static float shift(float position, float delta, int travel) {
        return travel <= 0 ? position : Math.max(0, Math.min(1, position + delta / travel));
    }
}

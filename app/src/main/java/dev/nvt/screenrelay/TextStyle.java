package dev.nvt.screenrelay;

record TextStyle(boolean emphasized, boolean centered) {
    static final TextStyle NORMAL = new TextStyle(false, false);

    static TextStyle estimate(float height, float median, int lines, int width,
            int leftSpace, int rightSpace, float inkRatio) {
        boolean shortLabel = lines == 1 && width < 12 * height;
        boolean centered = shortLabel && Math.min(leftSpace, rightSpace) >= height * 0.55f
                && Math.abs(leftSpace - rightSpace) <= height * 0.45f;
        boolean title = lines <= 2 && height >= 1.25f * median;
        boolean heavy = inkRatio >= 0.29f && inkRatio < 0.62f;
        return new TextStyle((title && inkRatio >= 0.16f) || (shortLabel && heavy), centered);
    }
}

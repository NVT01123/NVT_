package dev.nvt.screenrelay;

record ButtonPalette(int wash, int wave, int top, int middle, int bottom) {
    static final ButtonPalette FALLBACK = from(0xffb88745);

    static ButtonPalette from(int accent) {
        // Keep a visible press on pale wallpaper and dark labels on dark wallpaper.
        int base = blend(accent, 0x172029, 22);
        return new ButtonPalette(0x40000000 | base, blend(base, 0xffffff, 43),
                0xd6000000 | blend(base, 0xffffff, 80),
                0xb9000000 | blend(base, 0xffffff, 56),
                0xce000000 | blend(base, 0xffffff, 72));
    }

    private static int blend(int a, int b, int percent) {
        int rgb = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int x = (a >>> shift) & 255;
            int y = (b >>> shift) & 255;
            rgb |= ((x * (100 - percent) + y * percent + 50) / 100) << shift;
        }
        return rgb;
    }
}

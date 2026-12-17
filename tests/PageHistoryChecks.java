package dev.nvt.screenrelay;

import java.util.Arrays;
import java.util.List;

public final class PageHistoryChecks {
    private static PageHistory.Key key(String target, int width, int[] pixels) {
        return PageHistory.Key.read(target, width, pixels.length / width,
                (y, rows, buffer) -> System.arraycopy(pixels, y * width, buffer, 0, rows * width));
    }

    public static void main(String[] args) {
        checkReactivation();
        int width = 121;
        int[] pixels = new int[width * 193];
        Arrays.fill(pixels, 0xffeeeeee);
        PageHistory<String> history = new PageHistory<>();
        var original = key("vi", width, pixels);
        assert history.closest(original) == null;
        history.remember(original, List.of("Trang chủ", "Tìm kiếm"));
        for (int i = 0; i < 10; i++) {
            var repeated = key("vi", width, pixels.clone());
            var hit = history.closest(repeated);
            assert hit != null && hit.key().identical(repeated);
            assert hit.blocks().equals(List.of("Trang chủ", "Tìm kiếm"));
        }
        assert history.closest(key("en", width, pixels)) == null;
        assert history.closest(key("vi", 193, pixels)) == null;

        pixels[pixels.length - 1] ^= 1;
        var smallChange = key("vi", width, pixels);
        assert !smallChange.identical(original);
        assert history.closest(smallChange).key() == original;
        assert smallChange.unchanged(original, 0, 0, width, 191);
        assert !smallChange.unchanged(original, 119, 191, width, 193);
        history.remember(smallChange, List.of("Thay đổi"));
        assert history.closest(original).key() == original;
        for (int i = 0; i < 6; i++) {
            Arrays.fill(pixels, i);
            var other = key("vi", width, pixels);
            assert history.closest(other) == null;
            history.remember(other, List.of("Khác"));
        }
        assert history.closest(original) == null;
        history.clear();
        assert history.closest(key("vi", width, pixels)) == null;
        System.out.println("Page history passed: repeat, region change, return, target, size, eviction and stop");
    }

    private static void checkReactivation() {
        int width = 540;
        int[] pixels = new int[width * 960];
        Arrays.fill(pixels, 0xffffffff);
        for (int y = 155; y < 201; y++) Arrays.fill(pixels, y * width + 396, y * width + 500, 0xff489872);
        var first = key("vi", width, pixels);
        PageHistory<String> history = new PageHistory<>();
        history.remember(first, List.of("Miễn phí ship từ ¥99"));
        // With only a rotating search prompt, the navigation bar must never enter OCR again.
        assert first.changedBand(first) == null;
        Arrays.fill(pixels, 282 * width, 330 * width, 0xffcccccc);
        var prompt = key("vi", width, pixels);
        var band = prompt.changedBand(first);
        assert band != null && band.top() > 217 && band.top() <= 282 && band.bottom() >= 330;
        assert key("en", width, pixels).changedBand(first) == null;
        // Toggle off, change the feed and search prompt, then toggle on with no live scan.
        Arrays.fill(pixels, 240 * width, pixels.length, 0xff112233);
        var next = key("vi", width, pixels);
        assert next.changedBand(first) == null;
        var hit = history.closest(next);
        assert hit != null && !next.identical(hit.key());
        assert TranslationContinuity.withinLine(281,153,501,202, 281,149,501,217);
        assert !TranslationContinuity.withinLine(281,153,501,202, 281,149,640,217);
        assert next.unchanged(hit.key(),281,149,501,217);
        assert !next.unchanged(hit.key(),210,280,520,330);
        pixels[185 * width + 460] ^= 1;
        assert !key("vi", width, pixels).unchanged(first,281,149,501,217);
        pixels[185 * width + 460] ^= 1;
        pixels[216 * width + 460] ^= 1;
        var outside = key("vi", width, pixels);
        assert outside.unchanged(first,281,153,501,202);
        assert !outside.unchanged(first,281,149,501,217);
        assert history.closest(key("en", width, pixels)) == null;
    }
}

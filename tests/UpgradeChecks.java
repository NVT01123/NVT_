package dev.nvt.screenrelay;

import java.util.Arrays;
import java.util.Random;
import java.util.List;
import static dev.nvt.screenrelay.TranslationContext.*;

public final class UpgradeChecks {
    static final int W = 360, H = 720;
    static int[] page(int seed) {
        int[] pixels = new int[W * H];
        Random r = new Random(seed);
        for (int y = 0; y < H; y++) {
            if (y % 26 < 12) continue;
            for (int x = 15; x < W - 15; x++) {
                if (r.nextBoolean()) pixels[y * W + x] = 0xeeeeee;
            }
        }
        return pixels;
    }
    public static void main(String[] args) {
        int[] original = page(5);
        for (int dy : new int[]{-225, -85, 19, 121, 300}) {
            int[] shifted = page(8);
            System.arraycopy(original, Math.max(0, -dy) * W, shifted, Math.max(0, dy) * W, (H - Math.abs(dy)) * W);
            Arrays.fill(shifted, 0, W * 45, 0x555555);
            ScrollMatch match = ScrollMatch.find(original, shifted, W, H);
            assert match != null && match.dy() == dy && match.top() >= 45 : match;
            assert match.bottom() <= Math.min(H, H + dy);
        }
        assert ScrollMatch.find(original, original, W, H) == null;
        assert ScrollMatch.find(original, page(7), W, H) == null;
        assert ScrollMatch.find(new int[W*H], original, W, H) == null;
        assert TextStyle.estimate(32, 20, 1, 110, 51, 50, .23f).emphasized();
        assert TextStyle.estimate(20, 20, 1, 70, 28, 25, .22f).centered();
        assert !TextStyle.estimate(20, 20, 1, 70, 10, 90, .22f).centered();
        assert TextStyle.estimate(20, 20, 4, 300, 40, 40, .22f).equals(TextStyle.NORMAL);
        assert label("Charge", "vi", topic("Battery")).equals("Sạc");
        assert label("Charge", "vi", topic("Payment")).equals("Tính phí");
        assert label("Charge", "vi", topic("Payment battery")) == null;
        assert label("可用", "en", topic("存储")).equals("Available space");
        var matches = PROTECTED.matcher("Order AB-123 for $19.99, 128 GB at https://example.com/3 or a@b.net.").results()
                .map(m -> m.group()).toList();
        assert matches.equals(List.of("AB-123","$19.99","128 GB","https://example.com/3","a@b.net")) : matches;
        assert !PROTECTED.matcher("Open settings").find();
        assert preserved("Order AB-123 costs $19.99", "Đơn hàng AB-123 có giá $19.99");
        assert !preserved("Order AB-123 costs $19.99", "Đơn hàng AB-132 có giá $19.99");
        assert !preserved("Free space 128 GB", "Dung lượng trống 128");
        assert preserved("请将温度保持在 25°C 以下", "Giữ nhiệt độ dưới 25°C");
        int[] split = page(99);
        for (int y = 100; y < H - 100; y++) {
            System.arraycopy(original, (y - 65) * W, split, y * W, W / 2);
            System.arraycopy(original, (y + 77) * W + W / 2, split, y * W + W / 2, W / 2);
        }
        assert ScrollMatch.find(original, split, W, H) == null;
        System.out.println("Scroll, style and context checks passed");
    }
}

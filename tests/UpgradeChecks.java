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
    private static void checkNavigation() {
        for (int scale : new int[]{1, 2, 4}) {
            var parts = List.of(
                    new TextRow.Part(8 * scale, 0, 57 * scale, 20 * scale, "Home", "en"),
                    new TextRow.Part(127 * scale, 0, 169 * scale, 20 * scale, "搜索", "zh"),
                    new TextRow.Part(224 * scale, 1, 246 * scale, 20 * scale, "My", "en"),
                    new TextRow.Part(251 * scale, 0, 330 * scale, 19 * scale, "Account", "en"));
            var labels = TextRow.split("Home 搜索 My Account", 20 * scale, parts);
            assert labels.size() == 3;
            assert labels.get(0).equals(parts.get(0));
            assert labels.get(1).equals(parts.get(1));
            assert labels.get(2).equals(new TextRow.Part(224 * scale, 0, 330 * scale, 20 * scale,
                    "My Account", "en"));
            assert TextRow.split("My Account", 20 * scale, parts.subList(2, 4)).isEmpty();
        }
        var symbols = List.of(
                new TextRow.Part(0, 0, 18, 20, "首", "zh"),
                new TextRow.Part(20, 0, 39, 20, "页", "zh"),
                new TextRow.Part(115, 0, 134, 20, "我", "zh"),
                new TextRow.Part(135, 0, 155, 20, "的", "zh"));
        var han = TextRow.split("首页我的", 20, symbols);
        assert han.size() == 2 && han.get(0).text().equals("首页") && han.get(1).text().equals("我的");
        assert TextRow.split("首页消息我的", 20, symbols).isEmpty();
        var links = TextRow.split("More   example.com", 20, List.of(
                new TextRow.Part(0, 0, 52, 20, "More", "en"),
                new TextRow.Part(120, 0, 244, 20, "example.com", "en")));
        assert links.size() == 2 && ADDRESS.matcher(links.get(1).text()).matches();
        var sentence = List.of(new TextRow.Part(0, 0, 80, 20, "Change", "en"),
                new TextRow.Part(87, 0, 123, 20, "your", "en"),
                new TextRow.Part(131, 0, 211, 20, "settings", "en"));
        assert TextRow.split("Change your settings", 20, sentence).isEmpty();
    }

    private static void checkContinuity() {
        assert TranslationContinuity.normalize("  My\u00a0 \n Account ").equals("My Account");
        assert TranslationContinuity.normalize("Ca\u0300i\u200b đặt").equals("Cài đặt");
        assert TranslationContinuity.normalize("设 置  Wi-Fi").equals("设置 Wi-Fi");
        assert !TranslationContinuity.normalize("AB-123").equals(TranslationContinuity.normalize("AB-124"));
        assert TranslationContinuity.near(20, 20, 120, 44, 22, 17, 124, 42);
        assert !TranslationContinuity.near(20, 20, 120, 44, 20, 49, 120, 73);
        assert !TranslationContinuity.near(20, 20, 120, 44, 180, 20, 280, 44);
        assert TranslationContinuity.reuse("Charge", "vi", "vi", Topic.GENERAL, Topic.BATTERY, true);
        assert !TranslationContinuity.reuse("Charge", "vi", "vi", Topic.GENERAL, Topic.BATTERY, false);
        assert !TranslationContinuity.reuse("Charge", "vi", "vi", Topic.PAYMENT, Topic.BATTERY, true);
        assert TranslationContinuity.reuse("Home", "vi", "vi", Topic.PAYMENT, Topic.BATTERY, true);
        assert !TranslationContinuity.reuse("Home", "en", "vi", Topic.GENERAL, Topic.GENERAL, true);
    }

    private static void checkShoppingLabels() {
        for (String input : List.of("包邮 满¥99", "包 邮 满¥99)", "满¥99 包邮", "包邮（满¥99）")) {
            String label = TranslationContinuity.normalize(input);
            assert "Miễn phí ship từ ¥99".equals(label(label, "vi", Topic.GENERAL)) : input;
            assert "Free shipping from ¥99".equals(label(label, "en", Topic.GENERAL));
        }
        assert "Miễn phí ship".equals(label("包邮", "vi", Topic.GENERAL));
        assert "Từ ￥159.50".equals(label("满￥159.50", "vi", Topic.GENERAL));
        assert "Free shipping from 129 yuan".equals(label("满129元包邮", "en", Topic.PAYMENT));
        assert "Phối đồ".equals(label("穿搭", "vi", Topic.GENERAL));
        assert "Đồ gia dụng".equals(label("家居好物", "vi", Topic.GENERAL));
        assert "Giỏ hàng".equals(label("购物车", "vi", Topic.GENERAL));
        assert label("包邮满¥99 7天", "vi", Topic.GENERAL) == null;
        assert label("满99", "vi", Topic.GENERAL) == null;
        assert label("包邮满¥99", "zh", Topic.GENERAL) == null;
        assert !preserved("包邮满￥99", "Miễn phí ship từ 99");
        for (String input : List.of("包邮满¥99", "包邮满¥ 123", "满￥59.99", "3C数码")) {
            assert preserved(input, label(input, "vi", Topic.GENERAL));
        }
    }

    public static void main(String[] args) {
        checkContinuity();
        checkNavigation();
        checkShoppingLabels();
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
        System.out.println("Navigation, scroll, style, context and continuity checks passed");
    }
}

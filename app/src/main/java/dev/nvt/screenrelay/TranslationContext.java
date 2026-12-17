package dev.nvt.screenrelay;

import java.util.Locale;
import java.util.regex.Pattern;

final class TranslationContext {
    private TranslationContext() {}

    static final Pattern ADDRESS = Pattern.compile(
            "(?i)(?<![\\w@])(?:(?:https?|ftp)\\s*:\\s*//[^\\s<>，。！？]+"
            + "|[a-z0-9._%+\\-]+@(?:[a-z0-9-]+\\.)+[a-z]{2,24}"
            + "|(?:[a-z0-9-]+\\.)+[a-z]{2,24}(?:[/?#][^\\s<>，。！？]*)?)(?![\\w@-])");
    static final Pattern PROTECTED = Pattern.compile("(?:" + ADDRESS.pattern() + ")"
            + "|(?<![a-zA-Z0-9])(?=[A-Z0-9_-]*[A-Z])(?=[A-Z0-9_-]*\\d)[A-Z0-9]+(?:[-_][A-Z0-9]+)*(?![a-zA-Z0-9])"
            + "|[$€£¥￥₫]?\\d+(?:[.,:/-]\\d+)*(?:\\s?(?:%|₫|°C|°F|(?i:GB|TB|MB|KB|GHz|MHz|Hz|mAh|km|kg|cm|mm|VND|USD)(?![a-zA-Z])))?");

    static boolean preserved(String source, String result) {
        if (result == null || result.isBlank()) return false;
        var expected = PROTECTED.matcher(source);
        var actual = PROTECTED.matcher(result);
        while (expected.find()) {
            if (!actual.find() || !expected.group().equals(actual.group())) return false;
        }
        return !actual.find();
    }

    enum Topic { GENERAL, BATTERY, PAYMENT, CAMERA, STORAGE }

    private static final Pattern POWER = Pattern.compile("battery|charger|charging|电池|充电");
    private static final Pattern MONEY = Pattern.compile("payment|invoice|checkout|credit card|付款|支付|账单");
    private static final Pattern PHOTO = Pattern.compile("camera|shutter|exposure|相机|快门|曝光");
    private static final Pattern DISK = Pattern.compile("storage|disk space|capacity|存储|容量");

    static Topic topic(String text) {
        String context = text.toLowerCase(Locale.ROOT);
        Topic result = Topic.GENERAL;
        if (POWER.matcher(context).find()) {
            result = Topic.BATTERY;
        }
        if (MONEY.matcher(context).find()) {
            if (result != Topic.GENERAL) return Topic.GENERAL;
            result = Topic.PAYMENT;
        }
        if (PHOTO.matcher(context).find()) {
            if (result != Topic.GENERAL) return Topic.GENERAL;
            result = Topic.CAMERA;
        }
        if (DISK.matcher(context).find()) {
            if (result != Topic.GENERAL) return Topic.GENERAL;
            result = Topic.STORAGE;
        }
        return result;
    }

    // Treat a shipping threshold as a unit even if OCR reads the badge
    // separately, or includes its rounded edge as a closing parenthesis.
    private static final Pattern SHIPPING = Pattern.compile(
            "(包邮)? *[（(]? *满 *([¥￥]? *[0-9]+(?:[.,][0-9]+)?元?) *[）)]? *(包邮)?");

    private static String shoppingLabel(String source, boolean vi) {
        return switch (source) {
            case "推荐" -> vi ? "Gợi ý" : "For you";
            case "穿搭" -> vi ? "Phối đồ" : "Outfits";
            case "家具" -> vi ? "Nội thất" : "Furniture";
            case "运动户外" -> vi ? "Thể thao ngoài trời" : "Sports & outdoors";
            case "全部" -> vi ? "Tất cả" : "All";
            case "家居好物" -> vi ? "Đồ gia dụng" : "Home picks";
            case "服饰配件" -> vi ? "Phụ kiện thời trang" : "Fashion accessories";
            case "3C数码", "3C 数码" -> vi ? "Điện tử 3C" : "3C electronics";
            case "潮玩盲盒" -> vi ? "Hộp mù đồ chơi" : "Blind boxes";
            case "消息" -> vi ? "Tin nhắn" : "Messages";
            case "购物车" -> vi ? "Giỏ hàng" : "Cart";
            case "我的淘宝" -> vi ? "Taobao của tôi" : "My Taobao";
            case "包邮" -> vi ? "Miễn phí ship" : "Free shipping";
            default -> {
                var match = SHIPPING.matcher(source);
                if (!match.matches()) yield null;
                boolean shipping = match.group(1) != null || match.group(3) != null;
                String amount = match.group(2);
                if (!shipping && !amount.endsWith("元") && !amount.startsWith("¥")
                        && !amount.startsWith("￥")) yield null;
                String prefix = shipping ? (vi ? "Miễn phí ship từ " : "Free shipping from ")
                        : (vi ? "Từ " : "From ");
                yield prefix + amount.replace("元", vi ? " tệ" : " yuan");
            }
        };
    }

    static String label(String source, String target, Topic topic) {
        if (source.length() <= 32 && (target.equals("vi") || target.equals("en"))) {
            String label = shoppingLabel(source, target.equals("vi"));
            if (label != null) return label;
        }
        String key = source.toLowerCase(Locale.ROOT);
        if (target.equals("vi")) {
            return switch (key) {
                case "charge" -> topic == Topic.BATTERY ? "Sạc" : topic == Topic.PAYMENT ? "Tính phí" : null;
                case "flash", "闪光灯" -> topic == Topic.CAMERA ? "Đèn flash" : null;
                case "free", "可用" -> topic == Topic.STORAGE ? "Còn trống" : null;
                case "level", "电量" -> topic == Topic.BATTERY ? "Mức pin" : null;
                case "balance", "余额" -> topic == Topic.PAYMENT ? "Số dư" : null;
                default -> null;
            };
        }
        if (!target.equals("en")) return null;
        return switch (key) {
            case "可用" -> topic == Topic.STORAGE ? "Available space" : null;
            case "电量" -> topic == Topic.BATTERY ? "Battery level" : null;
            case "余额" -> topic == Topic.PAYMENT ? "Balance" : null;
            case "闪光灯" -> topic == Topic.CAMERA ? "Flash" : null;
            default -> null;
        };
    }
}

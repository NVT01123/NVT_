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
            + "|[$€£¥₫]?\\d+(?:[.,:/-]\\d+)*(?:\\s?(?:%|₫|°C|°F|(?i:GB|TB|MB|KB|GHz|MHz|Hz|mAh|km|kg|cm|mm|VND|USD)(?![a-zA-Z])))?");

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

    static String label(String source, String target, Topic topic) {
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

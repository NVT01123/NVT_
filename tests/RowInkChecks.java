package dev.nvt.screenrelay;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;

public final class RowInkChecks {
    // Render the same row with a stable gap but change the padding that OCR
    // includes in its line box. No word/symbol coordinates are supplied.
    private static void check(Font font, boolean dark, int pad, int spaces, List<String> labels, String text) {
        var image = new BufferedImage(2400, 128, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setFont(font);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(dark ? Color.BLACK : Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(dark ? Color.WHITE : Color.BLACK);
        FontMetrics fm = g.getFontMetrics();
        int gap = spaces * fm.charWidth(' ');
        int x = 2;
        for (String label : labels) {
            g.drawString(label, x, 60);
            x += fm.stringWidth(label) + gap;
        }
        int width = x - gap + 2;
        int height = font.getSize() + 2 * pad;
        int[] pixels = image.getRGB(0, 60 - Math.round(font.getSize() * .84f) - pad, width, height,
                null, 0, width);
        float[] advances = new float[text.length()];
        for (int i = 0; i < text.length(); i++) advances[i] = fm.charWidth(text.charAt(i));
        g.dispose();
        List<RowInk.Span> spans = RowInk.spans(pixels, width, height);
        var boxes = RowInk.resolve(text, advances, spans, 0, 0, height, List.of());
        var actual = boxes.stream().map(TextRow.Part::text).toList();
        var jittered = boxes.stream().map(b -> new TextRow.Part(b.left() + 2, 1, b.right() - 1,
                height - 1, b.text(), "")).toList();
        assert boxes.equals(RowInk.resolve(text, advances, spans, 0, 0, height, jittered));
        assert actual.equals(labels.size() == 1 ? List.of() : labels)
                : font + " padding=" + pad + " spaces=" + spaces + " " + text + " " + spans + " " + actual;
    }

    public static void main(String[] args) {
        for (int size : new int[]{16, 24, 36}) {
            for (int pad : new int[]{0, 2, 4}) {
                Font font = new Font("SansSerif", Font.PLAIN, size);
                for (int spaces = 5; spaces <= 10; spaces++) {
                    check(font, spaces % 2 == 0, pad, spaces, List.of("Home", "Search", "My Account"),
                            "Home Search My Account");
                    if (font.canDisplayUpTo("首页消息我的") < 0) {
                        check(font, spaces % 2 != 0, pad, spaces, List.of("首页", "消息", "我的"), "首页消息我的");
                    }
                }
                check(font, false, pad, 1, List.of("Open your account settings"), "Open your account settings");
            }
        }
        var han = RowInk.labels("首页消息我的", new float[]{16,16,16,16,16,16},
                List.of(new RowInk.Span(1,31), new RowInk.Span(54,85), new RowInk.Span(120,149)));
        assert han.equals(List.of("首页", "消息", "我的"));
        assert RowInk.labels("Search", new float[]{10,10,10,10,10,10},
                List.of(new RowInk.Span(0,30), new RowInk.Span(80,110))).isEmpty();
        System.out.println("Rendered navigation rows passed");
    }
}

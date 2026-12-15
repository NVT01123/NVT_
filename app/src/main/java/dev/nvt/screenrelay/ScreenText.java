package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.util.LruCache;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class ScreenText implements AutoCloseable {
    record Block(Rect bounds, String text, float lineHeight, int lineCount, String languageHint) {}
    private record Line(Rect bounds, String text, String languageHint) {}
    record Caption(Rect bounds, String text, float lineHeight, int lineCount) {}

    private static final Pattern ADDRESS = Pattern.compile(
            "(?i)(?<![\\w@])(?:(?:https?|ftp)\\s*:\\s*//[^\\s<>]+"
            + "|[a-z0-9._%+\\-]+@(?:[a-z0-9-]+\\.)+[a-z]{2,24}"
            + "|(?:[a-z0-9-]+\\.)+[a-z]{2,24}(?:[/?#][^\\s<>]*)?)(?![\\w@-])");
    private static final String VIETNAMESE_MARKERS =
            "ăđơưảạấầẩẫậắằẳẵặẻẽẹếềểễệỉĩịỏọốồổỗộớờởỡợủũụứừửữựỳỷỹỵ";

    private final TextRecognizer latinRecognizer =
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private final TextRecognizer chineseRecognizer =
            TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
    private final LanguageIdentifier languageId = LanguageIdentification.getClient(
            new LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.40f).build());
    private final Map<String, Translator> translators = new HashMap<>();
    private final LruCache<String, String> cache = new LruCache<>(300);
    private boolean closed;

    Task<List<Block>> recognize(Bitmap bitmap) {
        InputImage input = InputImage.fromBitmap(bitmap, 0);
        Task<Text> latin = latinRecognizer.process(input);
        Task<Text> chinese = chineseRecognizer.process(input);
        return Tasks.whenAllComplete(latin, chinese).continueWith(ignored -> {
            if (!latin.isSuccessful() && !chinese.isSuccessful()) {
                throw new IllegalStateException("OCR failed", latin.getException());
            }

            List<Block> blocks = new ArrayList<>();
            List<Rect> chineseLineBounds = new ArrayList<>();
            List<List<Line>> latinLines = latin.isSuccessful()
                    ? latin.getResult().getTextBlocks().stream().map(ScreenText::readLines).toList()
                    : List.of();
            List<Rect> addressBounds = latinLines.stream().flatMap(List::stream)
                    .filter(line -> isAddress(line.text())).map(Line::bounds).toList();
            if (chinese.isSuccessful()) {
                for (Text.TextBlock block : chinese.getResult().getTextBlocks()) {
                    appendRuns(blocks, readLines(block), line -> {
                        if (latin.isSuccessful() && (line.text().codePoints().noneMatch(ScreenText::isHan)
                                || addressBounds.stream().anyMatch(bounds -> overlaps(line.bounds(), bounds)))) {
                            return false;
                        }
                        chineseLineBounds.add(line.bounds());
                        return true;
                    });
                }
            }
            for (List<Line> lines : latinLines) {
                appendRuns(blocks, lines, line -> chineseLineBounds.stream()
                        .noneMatch(bounds -> overlaps(line.bounds(), bounds)));
            }

            blocks.sort(Comparator.comparingInt((Block block) -> block.bounds().top)
                    .thenComparingInt(block -> block.bounds().left));
            return blocks;
        });
    }

    Task<List<Caption>> translate(List<Block> blocks, String target) {
        List<Task<Optional<Caption>>> pending = new ArrayList<>();
        for (Block block : blocks) {
            String text = block.text().replaceAll("\\s+", " ").trim();
            if (text.codePoints().noneMatch(Character::isLetter)) {
                continue;
            }
            pending.add(translateWithoutAddresses(text, target, block.languageHint()).onSuccessTask(result -> Tasks.forResult(
                    captionFor(block, text, result))));
        }
        return Tasks.whenAllComplete(pending.toArray(new Task<?>[0])).continueWith(ignored -> {
            List<Caption> captions = new ArrayList<>();
            Exception failure = null;
            for (Task<Optional<Caption>> task : pending) {
                if (task.isSuccessful()) {
                    task.getResult().ifPresent(captions::add);
                } else if (task.getException() != null) {
                    failure = task.getException();
                }
            }
            if (captions.isEmpty() && failure != null) {
                throw failure;
            }
            return captions;
        });
    }

    private static Optional<Caption> captionFor(Block block, String source, String result) {
        return result == null || result.isBlank() || source.equals(result)
                ? Optional.empty()
                : Optional.of(new Caption(block.bounds(), result, block.lineHeight(), block.lineCount()));
    }

    private Task<String> translateWithoutAddresses(String text, String target, String languageHint) {
        var addresses = ADDRESS.matcher(text);
        if (!addresses.find()) {
            return translate(text, target, languageHint);
        }
        List<Task<String>> parts = new ArrayList<>();
        int start = 0;
        do {
            parts.add(translatePart(text.substring(start, addresses.start()), target, languageHint));
            parts.add(Tasks.forResult(addresses.group()));
            start = addresses.end();
        } while (addresses.find());
        parts.add(translatePart(text.substring(start), target, languageHint));
        return Tasks.whenAllComplete(parts.toArray(new Task<?>[0])).continueWith(ignored -> {
            StringBuilder joined = new StringBuilder();
            for (Task<String> part : parts) {
                if (!part.isSuccessful()) {
                    throw new IllegalStateException("Unable to translate text around an address",
                            part.getException());
                }
                joined.append(part.getResult());
            }
            return joined.toString();
        });
    }

    private Task<String> translatePart(String part, String target, String languageHint) {
        String text = part.strip();
        if (text.codePoints().noneMatch(Character::isLetter)) {
            return Tasks.forResult(part);
        }
        int start = part.indexOf(text);
        return translate(text, target, languageHint).onSuccessTask(result -> Tasks.forResult(
                part.substring(0, start) + result + part.substring(start + text.length())));
    }

    private Task<String> translate(String text, String target, String languageHint) {
        String key = target + "\n" + languageHint + "\n" + text;
        String cached = cache.get(key);
        if (cached != null) {
            return Tasks.forResult(cached);
        }
        if (hasChineseScript(text)) {
            return translateFrom(text, TranslateLanguage.CHINESE, target, key);
        }
        if (hasVietnameseMarkers(text)) {
            return translateFrom(text, TranslateLanguage.VIETNAMESE, target, key);
        }
        return languageId.identifyLanguage(text).continueWithTask(result -> {
            if (closed) {
                return Tasks.forException(new IllegalStateException("ScreenText closed"));
            }
            String detected = result.isSuccessful() ? result.getResult() : null;
            String source = translateLanguage(detected);
            String hint = translateLanguage(languageHint);
            boolean latin = text.codePoints().anyMatch(
                    ch -> Character.UnicodeScript.of(ch) == Character.UnicodeScript.LATIN);
            if (source == null) {
                source = hint != null ? hint : latin ? TranslateLanguage.ENGLISH : null;
            } else if (latin && TranslateLanguage.VIETNAMESE.equals(target)
                    && target.equals(source) && TranslateLanguage.ENGLISH.equals(hint)
                    && text.codePoints().allMatch(ch -> ch < 128)) {
                // Short English controls can be classified as Vietnamese in isolation.
                source = hint;
            }
            return translateFrom(text, source, target, key);
        });
    }

    private static String translateLanguage(String tag) {
        return tag == null ? null
                : TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(tag).getLanguage());
    }

    private static boolean hasVietnameseMarkers(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .codePoints().anyMatch(ch -> VIETNAMESE_MARKERS.indexOf(ch) >= 0);
    }

    private static boolean isAddress(String text) {
        return ADDRESS.matcher(text.strip()).matches();
    }

    private Task<String> translateFrom(String text, String source, String target, String cacheKey) {
        if (source == null || source.equals(target)) {
            return Tasks.forResult(text);
        }
        Translator translator = translators.computeIfAbsent(source + "-" + target, ignored ->
                Translation.getClient(new TranslatorOptions.Builder()
                        .setSourceLanguage(source).setTargetLanguage(target).build()));
        return translator.downloadModelIfNeeded().onSuccessTask(ignored -> closed
                ? Tasks.forException(new IllegalStateException("ScreenText closed"))
                : translator.translate(text))
                .addOnSuccessListener(result -> cache.put(cacheKey, result));
    }

    private static boolean hasChineseScript(String text) {
        return text.codePoints().anyMatch(ScreenText::isHan) && text.codePoints().noneMatch(ch -> {
            var script = Character.UnicodeScript.of(ch);
            return script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL;
        });
    }

    private static List<Line> readLines(Text.TextBlock block) {
        List<Line> lines = new ArrayList<>();
        for (Text.Line line : block.getLines()) {
            Rect bounds = line.getBoundingBox();
            if (bounds != null && !bounds.isEmpty() && !line.getText().isBlank()) {
                lines.add(new Line(bounds, line.getText(),
                        languageHint(line.getText(), line.getRecognizedLanguage())));
            }
        }
        Rect bounds = block.getBoundingBox();
        if (lines.isEmpty() && bounds != null && !bounds.isEmpty() && !block.getText().isBlank()) {
            lines.add(new Line(bounds, block.getText(),
                    languageHint(block.getText(), block.getRecognizedLanguage())));
        }
        return lines;
    }

    private static String languageHint(String text, String recognized) {
        if (hasChineseScript(text)) {
            return TranslateLanguage.CHINESE;
        }
        if (hasVietnameseMarkers(text)) {
            return TranslateLanguage.VIETNAMESE;
        }
        String hint = translateLanguage(recognized);
        return hint == null ? "" : hint;
    }

    private static void appendRuns(List<Block> blocks, List<Line> lines, Predicate<Line> include) {
        List<Line> run = new ArrayList<>();
        for (Line line : lines) {
            boolean accepted = !isAddress(line.text()) && include.test(line);
            if (!accepted || (!run.isEmpty() && !run.get(0).languageHint().equals(line.languageHint()))) {
                appendRun(blocks, run);
                run.clear();
            }
            if (accepted) {
                run.add(line);
            }
        }
        appendRun(blocks, run);
    }

    private static void appendRun(List<Block> blocks, List<Line> lines) {
        if (lines.isEmpty()) {
            return;
        }
        Rect bounds = new Rect(lines.get(0).bounds());
        StringJoiner text = new StringJoiner(" ");
        int[] heights = new int[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            bounds.union(line.bounds());
            text.add(line.text());
            heights[i] = line.bounds().height();
        }
        blocks.add(new Block(bounds, text.toString(), lineHeight(heights, lines.size(), bounds.height()),
                lines.size(), lines.get(0).languageHint()));
    }

    private static float lineHeight(int[] heights, int count, int blockHeight) {
        if (count == 0) {
            return (float) blockHeight / Math.max(1, heights.length);
        }
        Arrays.sort(heights, 0, count);
        return (heights[(count - 1) / 2] + heights[count / 2]) / 2f;
    }

    private static boolean overlaps(Rect a, Rect b) {
        Rect overlap = new Rect(a);
        return overlap.intersect(b)
                && (long) overlap.width() * overlap.height() * 2 >= (long) a.width() * a.height();
    }

    private static boolean isHan(int letter) {
        return Character.UnicodeScript.of(letter) == Character.UnicodeScript.HAN;
    }

    @Override
    public void close() {
        closed = true;
        latinRecognizer.close();
        chineseRecognizer.close();
        languageId.close();
        translators.values().forEach(Translator::close);
        translators.clear();
    }

}

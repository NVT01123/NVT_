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
import java.util.concurrent.ForkJoinPool;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class ScreenText implements AutoCloseable {
    // Decisions live only as long as their screen blocks. A null caption means the
    // translation succeeded but the original text should remain visible.
    private record Decision(String target, TranslationContext.Topic topic, Caption caption) {}

    record Block(Rect bounds, String text, float lineHeight, int lineCount, String languageHint,
            TextStyle style, Decision decision) {
        Block(Rect bounds, String text, float lineHeight, int lineCount, String languageHint, TextStyle style) {
            this(bounds, TranslationContinuity.normalize(text), lineHeight, lineCount, languageHint, style, null);
        }

        Block at(Rect box) {
            Block moved = new Block(box, text, lineHeight, lineCount, languageHint, style, null);
            return moved.reuse(this);
        }

        Block styled(TextStyle value) {
            return new Block(bounds, text, lineHeight, lineCount, languageHint, value, null);
        }

        Block reuse(Block previous) {
            if (previous.decision == null || previous == this) return this;
            Caption old = previous.decision.caption();
            return resolved(previous.decision.target(), previous.decision.topic(), previous.languageHint,
                    old == null ? text : old.text());
        }

        Block resolved(String target, TranslationContext.Topic topic, String hint, String result) {
            if (result == null || result.isBlank()) {
                return new Block(bounds, text, lineHeight, lineCount, hint, style, null);
            }
            Caption caption = text.equals(result) ? null : new Caption(bounds, result, lineHeight, lineCount, style);
            return new Block(bounds, text, lineHeight, lineCount, hint, style, new Decision(target, topic, caption));
        }
    }
    private record Line(Rect bounds, String text, String languageHint, boolean separate) {}
    record Caption(Rect bounds, String text, float lineHeight, int lineCount, TextStyle style) {}

    private static final Pattern ADDRESS = TranslationContext.ADDRESS;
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
    private final Map<String, Task<String>> pendingTranslations = new HashMap<>();
    private final Map<String, Task<Void>> downloads = new HashMap<>();
    private boolean closed;

    Task<List<Block>> recognize(Bitmap bitmap) {
        return Tasks.forResult(bitmap).continueWith(ForkJoinPool.commonPool(), task -> {
            int width = bitmap.getWidth(), height = bitmap.getHeight();
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            return BadgeInk.flatten(pixels, width, height)
                    ? Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888) : bitmap;
        }).onSuccessTask(prepared -> {
            if (closed) return Tasks.forException(new IllegalStateException("Recognizer closed"));
            return recognizePrepared(bitmap, prepared);
        });
    }

    private Task<List<Block>> recognizePrepared(Bitmap bitmap, Bitmap prepared) {
        InputImage input = InputImage.fromBitmap(prepared, 0);
        Task<Text> latin = latinRecognizer.process(input);
        Task<Text> chinese = chineseRecognizer.process(input);
        return Tasks.whenAllComplete(latin, chinese).continueWith(ForkJoinPool.commonPool(), ignored -> {
            if (!latin.isSuccessful() && !chinese.isSuccessful()) {
                throw new IllegalStateException("OCR failed", latin.getException());
            }

            List<Block> blocks = new ArrayList<>();
            RowLayout layout = new RowLayout(prepared);
            List<Rect> chineseLineBounds = new ArrayList<>();
            List<List<Line>> latinLines = latin.isSuccessful()
                    ? latin.getResult().getTextBlocks().stream().map(block -> readLines(block, layout)).toList()
                    : List.of();
            List<Rect> addressBounds = latinLines.stream().flatMap(List::stream)
                    .filter(line -> isAddress(line.text())).map(Line::bounds).toList();
            if (chinese.isSuccessful()) {
                for (Text.TextBlock block : chinese.getResult().getTextBlocks()) {
                    appendRuns(blocks, readLines(block, layout), line -> {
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
            return BlockStyle.apply(bitmap, blocks);
        });
    }

    private static TranslationContext.Topic topicFor(Block current, List<Block> blocks) {
        if (!TranslationOptions.CONTEXT || current.text().length() > 24) {
            return TranslationContext.Topic.GENERAL;
        }
        StringBuilder nearby = new StringBuilder();
        Rect a = current.bounds();
        for (Block other : blocks) {
            if (current == other) continue;
            Rect b = other.bounds();
            int gap = Math.max(b.top - a.bottom, a.top - b.bottom);
            if (gap <= current.lineHeight() * 3 && Math.min(a.right, b.right) > Math.max(a.left, b.left)) {
                nearby.append(other.text()).append(' ');
            }
        }
        return TranslationContext.topic(nearby.toString());
    }

    static List<Caption> captions(List<Block> blocks) {
        List<Caption> result = new ArrayList<>();
        for (Block block : blocks) {
            if (block.decision != null && block.decision.caption() != null) {
                result.add(block.decision.caption());
            }
        }
        return result;
    }

    Task<List<Caption>> translate(List<Block> blocks, String target) {
        return translatePage(blocks, target, List.of(), false)
                .onSuccessTask(page -> Tasks.forResult(captions(page)));
    }

    static boolean complete(List<Block> blocks) {
        return !blocks.isEmpty() && blocks.stream().allMatch(b -> b.decision != null
                || b.text().codePoints().noneMatch(Character::isLetter));
    }

    // OCR may vary the line height even when the source is unchanged. Verify
    // all additional pixels as well, including any digit outside the old box.
    private static boolean covers(Rect old, Rect current, Predicate<Rect> unchanged) {
        if (old.contains(current)) return true; // The caller already checked old.
        if (!TranslationContinuity.withinLine(old.left, old.top, old.right, old.bottom,
                current.left, current.top, current.right, current.bottom)) return false;
        Rect union = new Rect(old);
        union.union(current);
        return unchanged.test(union);
    }

    static List<Block> restoreUnchanged(List<Block> fresh, List<Block> old, Predicate<Rect> unchanged) {
        List<Block> result = new ArrayList<>(fresh);
        // If OCR has joined multiple old labels, verify the spaces between them too.
        for (Block current : fresh) {
            if (current.decision != null) continue;
            Rect box = current.bounds();
            List<Block> covered = old.stream().filter(b -> Rect.intersects(box, b.bounds())).toList();
            if (covered.size() < 2 || covered.stream().anyMatch(b -> b.decision == null)) continue;
            Rect union = new Rect(covered.get(0).bounds());
            for (Block b : covered) union.union(b.bounds());
            if (!TranslationContinuity.withinLine(box.left, box.top, box.right, box.bottom,
                    union.left, union.top, union.right, union.bottom)
                    || !unchanged.test(union) || !covers(union, box, unchanged)
                    || result.stream().anyMatch(b -> b != current && Rect.intersects(union, b.bounds()))) continue;
            result.remove(current);
            result.addAll(covered);
        }
        for (Block prior : old) {
            Rect box = prior.bounds();
            if (prior.decision == null || box.isEmpty() || !unchanged.test(box)) continue;
            boolean conflict = result.stream().anyMatch(b -> Rect.intersects(box, b.bounds())
                    && (b.decision != null || !covers(box, b.bounds(), unchanged)));
            if (conflict) continue;
            result.removeIf(b -> Rect.intersects(box, b.bounds()));
            result.add(prior);
        }
        result.sort(Comparator.comparingInt((Block b) -> b.bounds().top).thenComparingInt(b -> b.bounds().left));
        return result;
    }

    private static Block match(Block block, List<Block> previous) {
        // Verified scroll blocks and unchanged neighbours already carry their own decision.
        if (block.decision != null) return block;
        Rect a = block.bounds();
        Block found = null;
        for (Block old : previous) {
            if (old.decision == null || !old.text().equals(block.text())) continue;
            Rect b = old.bounds();
            if (TranslationContinuity.near(a.left, a.top, a.right, a.bottom, b.left, b.top, b.right, b.bottom)) {
                if (found != null) return null; // Two plausible matches, resolve afresh.
                found = old;
            }
        }
        return found;
    }

    Task<List<Block>> translatePage(List<Block> blocks, String target, List<Block> previous, boolean local) {
        List<Block> page = new ArrayList<>(blocks);
        List<Block> matches = new ArrayList<>(blocks.size());
        int matched = 0;
        for (Block block : blocks) {
            Block old = match(block, previous);
            matches.add(old);
            if (old != null) matched++;
        }
        boolean samePage = local || matched * 2 >= Math.max(blocks.size(), previous.size());
        Map<Integer, Task<Block>> pending = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            String text = block.text();
            if (text.codePoints().noneMatch(Character::isLetter)) continue;
            TranslationContext.Topic topic = topicFor(block, blocks);
            Block old = matches.get(i);
            if (old != null && TranslationContinuity.reuse(text, target, old.decision.target(),
                    topic, old.decision.topic(), samePage || old == block)) {
                page.set(i, block.reuse(old));
                continue;
            }
            // A failed new decision must not publish an old target or meaning.
            if (block.decision != null) {
                page.set(i, new Block(block.bounds(), text, block.lineHeight(), block.lineCount(),
                        block.languageHint(), block.style(), null));
            }
            String hint = old != null && !old.languageHint().isEmpty() ? old.languageHint() : block.languageHint();
            pending.put(i, translateProtected(text, target, hint, topic).onSuccessTask(result ->
                    Tasks.forResult(block.resolved(target, topic, hint, result))));
        }
        if (pending.isEmpty()) return Tasks.forResult(page);
        return Tasks.whenAllComplete(pending.values().toArray(new Task<?>[0])).continueWith(ignored -> {
            Exception failure = null;
            for (var entry : pending.entrySet()) {
                Task<Block> task = entry.getValue();
                if (task.isSuccessful()) {
                    page.set(entry.getKey(), task.getResult());
                } else if (task.getException() != null) {
                    failure = task.getException();
                }
            }
            if (failure != null && page.stream().noneMatch(b -> b.decision != null && b.decision.caption() != null)) {
                throw failure;
            }
            return page;
        });
    }

    private Task<String> translateProtected(String text, String target, String languageHint,
            TranslationContext.Topic topic) {
        var addresses = (TranslationOptions.CONTEXT ? TranslationContext.PROTECTED : ADDRESS).matcher(text);
        if (!addresses.find()) {
            return translate(text, target, languageHint, topic);
        }
        // Retain sentence context around quantities when ML Kit reproduces them verbatim.
        // Links and email addresses are always passed through unchanged.
        if (TranslationOptions.CONTEXT && !ADDRESS.matcher(text).find()) {
            String words = TranslationContext.PROTECTED.matcher(text).replaceAll(" ");
            if (words.codePoints().noneMatch(Character::isLetter)) return Tasks.forResult(text);
            return translate(text, target, languageHint, topic).onSuccessTask(result ->
                    TranslationContext.preserved(text, result) ? Tasks.forResult(result)
                            : translateFragments(text, target, languageHint));
        }
        return translateFragments(text, target, languageHint);
    }

    private Task<String> translateFragments(String text, String target, String languageHint) {
        var addresses = (TranslationOptions.CONTEXT ? TranslationContext.PROTECTED : ADDRESS).matcher(text);
        if (!addresses.find()) return Tasks.forResult(text);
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
        return translate(text, target, languageHint, TranslationContext.Topic.GENERAL).onSuccessTask(result -> Tasks.forResult(
                part.substring(0, start) + result + part.substring(start + text.length())));
    }

    private Task<String> translate(String text, String target, String languageHint, TranslationContext.Topic topic) {
        String contextual = TranslationContext.label(text, target, topic);
        if (contextual != null) return Tasks.forResult(contextual);
        // OCR language hints can alternate between frames for identical short labels.
        // Consult the contextual glossary first, then share the model result for the session.
        String key = "mlkit-v4/" + target + "\n" + text;
        String cached = cache.get(key);
        if (cached != null) {
            return Tasks.forResult(cached);
        }
        Task<String> pending = pendingTranslations.get(key);
        if (pending != null) {
            return pending;
        }
        Task<String> task = translateUncached(text, target, languageHint);
        pendingTranslations.put(key, task);
        task.addOnCompleteListener(done -> {
            pendingTranslations.remove(key);
            if (!closed && done.isSuccessful() && done.getResult() != null) {
                cache.put(key, done.getResult());
            }
        });
        return task;
    }

    private Task<String> translateUncached(String text, String target, String languageHint) {
        if (hasChineseScript(text)) {
            return translateFrom(text, TranslateLanguage.CHINESE, target);
        }
        if (hasVietnameseMarkers(text)) {
            return translateFrom(text, TranslateLanguage.VIETNAMESE, target);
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
            return translateFrom(text, source, target);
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

    private Task<String> translateFrom(String text, String source, String target) {
        if (source == null || source.equals(target)) {
            return Tasks.forResult(text);
        }
        String pair = source + "-" + target;
        Translator translator = translators.computeIfAbsent(pair, ignored ->
                Translation.getClient(new TranslatorOptions.Builder()
                        .setSourceLanguage(source).setTargetLanguage(target).build()));
        Task<Void> ready = downloads.get(pair);
        if (ready == null) {
            ready = translator.downloadModelIfNeeded();
            downloads.put(pair, ready);
            ready.addOnCompleteListener(done -> {
                if (!done.isSuccessful()) {
                    downloads.remove(pair);
                }
            });
        }
        return ready.onSuccessTask(ignored -> closed
                ? Tasks.forException(new IllegalStateException("ScreenText closed"))
                : translator.translate(text));
    }

    private static boolean hasChineseScript(String text) {
        return text.codePoints().anyMatch(ScreenText::isHan) && text.codePoints().noneMatch(ch -> {
            var script = Character.UnicodeScript.of(ch);
            return script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL;
        });
    }

    private static List<TextRow.Part> splitRow(Text.Line line, int height) {
        List<TextRow.Part> parts = new ArrayList<>();
        for (Text.Element word : line.getElements()) {
            String text = word.getText().strip();
            if (text.isEmpty()) continue;
            Rect box = word.getBoundingBox();
            if (box == null || box.isEmpty()) return List.of();
            String language = word.getRecognizedLanguage();
            // Some recognizers emit an entire row of Han characters as one element.
            if (box.width() > 2 * height) {
                List<TextRow.Part> symbols = new ArrayList<>();
                for (Text.Symbol symbol : word.getSymbols()) {
                    Rect b = symbol.getBoundingBox();
                    if (b == null || b.isEmpty() || symbol.getText().isBlank()) continue;
                    symbols.add(new TextRow.Part(b.left, b.top, b.right, b.bottom, symbol.getText(), language));
                }
                List<TextRow.Part> groups = TextRow.split(text, height, symbols);
                if (!groups.isEmpty()) {
                    parts.addAll(groups);
                    continue;
                }
            }
            parts.add(new TextRow.Part(box.left, box.top, box.right, box.bottom, text, language));
        }
        return TextRow.split(line.getText(), height, parts);
    }

    private static List<Line> readLines(Text.TextBlock block, RowLayout layout) {
        List<Line> lines = new ArrayList<>();
        for (Text.Line line : block.getLines()) {
            Rect bounds = line.getBoundingBox();
            if (bounds != null && !bounds.isEmpty() && !line.getText().isBlank()) {
                List<TextRow.Part> labels = layout.resolve(bounds, line.getText().strip(),
                        splitRow(line, bounds.height()));
                if (labels.isEmpty()) {
                    lines.add(new Line(bounds, line.getText(),
                            languageHint(line.getText(), line.getRecognizedLanguage()), false));
                } else {
                    for (TextRow.Part label : labels) {
                        Rect box = new Rect(label.left(), label.top(), label.right(), label.bottom());
                        lines.add(new Line(box, label.text(), languageHint(label.text(), label.language()), true));
                    }
                }
            }
        }
        Rect bounds = block.getBoundingBox();
        if (lines.isEmpty() && bounds != null && !bounds.isEmpty() && !block.getText().isBlank()) {
            lines.add(new Line(bounds, block.getText(),
                    languageHint(block.getText(), block.getRecognizedLanguage()), false));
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
        if (hint == null && text.length() <= 24 && text.chars().allMatch(ch -> ch < 128)
                && text.chars().anyMatch(Character::isLetter)) {
            return TranslateLanguage.ENGLISH;
        }
        return hint == null ? "" : hint;
    }

    private static boolean continues(Line previous, Line next) {
        Rect a = previous.bounds();
        Rect b = next.bounds();
        return !previous.separate() && !next.separate() && previous.languageHint().equals(next.languageHint())
                && TextGeometry.continues(a.left, a.right, a.bottom, a.height(),
                        b.left, b.right, b.top, b.height());
    }

    private static void appendRuns(List<Block> blocks, List<Line> lines, Predicate<Line> include) {
        List<Line> run = new ArrayList<>();
        for (Line line : lines) {
            boolean accepted = !isAddress(line.text()) && include.test(line);
            if (!accepted || (!run.isEmpty() && !continues(run.get(run.size() - 1), line))) {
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
        StringBuilder text = new StringBuilder();
        int[] heights = new int[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            bounds.union(line.bounds());
            String part = line.text().strip();
            if (!text.isEmpty() && !(isHan(text.codePointBefore(text.length())) && isHan(part.codePointAt(0)))) {
                text.append(' ');
            }
            text.append(part);
            heights[i] = line.bounds().height();
        }
        blocks.add(new Block(bounds, text.toString(), lineHeight(heights, lines.size(), bounds.height()),
                lines.size(), lines.get(0).languageHint(), lines.get(0).separate()
                        ? new TextStyle(false, true) : TextStyle.NORMAL));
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
        cache.evictAll();
        pendingTranslations.clear();
        downloads.clear();
    }

}

package dev.nvt.screenrelay;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Debug;
import android.os.PowerManager;
import android.os.SystemClock;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Test APK only. All inputs come from the synthetic reference set, never MediaProjection. */
public final class TranslationBenchmark extends Instrumentation {
    private ScreenText engine;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle status = new Bundle();
        int result = Activity.RESULT_CANCELED;
        try (BufferedReader rows = new BufferedReader(new InputStreamReader(
                getContext().getAssets().open("reference.tsv"), java.nio.charset.StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new File(getTargetContext().getCacheDir(), "translation.tsv"))) {
            runOnMainSync(() -> engine = new ScreenText());
            rows.readLine();
            out.println("id\tsource\ttarget\ttext\treference\tdirect\tocr\tpipeline\tdirect_ms\tocr_ms\tpipeline_ms\tpss_kb\tthermal");
            String row;
            int id = 0;
            while ((row = rows.readLine()) != null) {
                String[] entry = row.split("\t");
                runCase(out, ++id, "zh", "vi", entry[0], entry[2]);
                runCase(out, ++id, "en", "vi", entry[1], entry[2]);
                runCase(out, ++id, "zh", "en", entry[0], entry[1]);
            }
            if (out.checkError() || id < 100) throw new IllegalStateException("Incomplete benchmark");
            status.putInt("cases", id);
            result = Activity.RESULT_OK;
        } catch (Exception error) {
            status.putString("error", error.toString());
        } finally {
            if (engine != null) runOnMainSync(engine::close);
            finish(result, status);
        }
    }

    private <T> T await(Supplier<Task<T>> supplier) throws Exception {
        AtomicReference<Task<T>> ref = new AtomicReference<>();
        runOnMainSync(() -> ref.set(supplier.get()));
        return Tasks.await(ref.get(), 120, TimeUnit.SECONDS);
    }

    private String translate(List<ScreenText.Block> blocks, String target) throws Exception {
        if (blocks.isEmpty()) return "";
        List<ScreenText.Caption> captions = await(() -> engine.translate(blocks, target));
        return blocks.stream().map(block -> captions.stream().filter(c -> c.bounds().equals(block.bounds()))
                .map(ScreenText.Caption::text).findFirst().orElse(block.text())).collect(Collectors.joining(" "));
    }

    private void runCase(PrintWriter out, int id, String source, String target, String input,
            String reference) throws Exception {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(38);
        paint.setColor(id % 2 == 0 ? Color.BLACK : Color.WHITE);
        int width = (int) Math.ceil(paint.measureText(input)) + 64;
        Bitmap image = Bitmap.createBitmap(width, 104, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.drawColor(id % 2 == 0 ? Color.WHITE : Color.BLACK);
        canvas.drawText(input, 32, 65, paint);
        long start = SystemClock.elapsedRealtime();
        String direct = translate(List.of(new ScreenText.Block(new Rect(0, 0, width, 104), input,
                38, 1, source, TextStyle.NORMAL)), target);
        long recognizedAt = SystemClock.elapsedRealtime();
        List<ScreenText.Block> blocks = await(() -> engine.recognize(image));
        long translatedAt = SystemClock.elapsedRealtime();
        String ocr = blocks.stream().map(ScreenText.Block::text).collect(Collectors.joining(" "));
        String pipeline = translate(blocks, target);
        long end = SystemClock.elapsedRealtime();
        int thermal = getTargetContext().getSystemService(PowerManager.class).getCurrentThermalStatus();
        out.println(String.join("\t", Integer.toString(id), source, target, input, reference,
                clean(direct), clean(ocr), clean(pipeline), Long.toString(recognizedAt - start),
                Long.toString(translatedAt - recognizedAt), Long.toString(end - recognizedAt),
                Long.toString(Debug.getPss()), Integer.toString(thermal)));
        out.flush();
    }

    private static String clean(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }
}

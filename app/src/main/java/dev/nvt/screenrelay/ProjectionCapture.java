package dev.nvt.screenrelay;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.util.Log;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

final class ProjectionCapture implements AutoCloseable {
    private static final int MAX_FRAME_EDGE = 1920;
    private static final int PREVIEW_WIDTH = ScreenChangeDetector.WIDTH;
    private static final int PREVIEW_HEIGHT = ScreenChangeDetector.HEIGHT;
    private static final long COMPOSITION_DELAY_MS = 65;
    private static final long FRAME_TIMEOUT_MS = 400;
    private final Handler main;
    private final MediaProjection projection;
    private final Runnable onStopped;
    private final Runnable onResized;
    private final Runnable onFrameAvailable;
    private final int density;
    private final Runnable readFrame = this::deliverFrame;
    private final Runnable timeout = () -> complete(null);
    private final MediaProjection.Callback lifecycle = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            onStopped.run();
        }

        @Override
        public void onCapturedContentResize(int width, int height) {
            if (!closed && width > 0 && height > 0
                    && (width != displayBounds.width() || height != displayBounds.height())) {
                try {
                    setSize(width, height);
                    onResized.run();
                } catch (RuntimeException failure) {
                    Log.w("ScreenRelay", "Unable to resize capture", failure);
                    onStopped.run();
                }
            }
        }
    };

    private ImageReader reader;
    private VirtualDisplay display;
    private Image latest;
    private Rect displayBounds = new Rect();
    private Consumer<ScreenCanvas.Frame> pending;
    private long frameNumber;
    private long minimumFrame;
    private boolean readyToRead;
    private boolean paused;
    private boolean closed;

    ProjectionCapture(Handler main, MediaProjection projection, Rect bounds, int density,
            Runnable onStopped, Runnable onResized, Runnable onFrameAvailable) {
        this.main = main;
        this.projection = projection;
        this.density = density;
        this.onStopped = onStopped;
        this.onResized = onResized;
        this.onFrameAvailable = onFrameAvailable;
        projection.registerCallback(lifecycle, main);
        try {
            setSize(bounds.width(), bounds.height());
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private void setSize(int width, int height) {
        cancelRequest();
        displayBounds = new Rect(0, 0, width, height);
        float scale = Math.min(1f, MAX_FRAME_EDGE / (float) Math.max(width, height));
        int imageWidth = Math.max(1, Math.round(width * scale));
        int imageHeight = Math.max(1, Math.round(height * scale));
        ImageReader previous = reader;
        disposeLatest();
        reader = ImageReader.newInstance(imageWidth, imageHeight, PixelFormat.RGBA_8888, 4);
        reader.setOnImageAvailableListener(this::receiveFrame, main);
        try {
            if (display == null) {
                display = projection.createVirtualDisplay("Screen Relay", imageWidth, imageHeight, density,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, main);
                if (display == null) {
                    throw new IllegalStateException("Unable to create the capture display");
                }
            } else {
                display.resize(imageWidth, imageHeight, density);
                if (!paused) {
                    display.setSurface(reader.getSurface());
                }
            }
        } finally {
            if (previous != null) {
                previous.close();
            }
        }
    }

    void requestFrame(boolean afterOverlayChange, Consumer<ScreenCanvas.Frame> callback) {
        cancelRequest();
        if (paused) {
            display.setSurface(reader.getSurface());
            paused = false;
        }
        pending = callback;
        minimumFrame = frameNumber + (afterOverlayChange ? 1 : 0);
        readyToRead = !afterOverlayChange;
        if (afterOverlayChange) {
            main.postDelayed(readFrame, COMPOSITION_DELAY_MS);
        } else {
            deliverFrame();
        }
        if (pending != null) {
            main.postDelayed(timeout, FRAME_TIMEOUT_MS);
        }
    }

    private void receiveFrame(ImageReader source) {
        if (reader != source || closed) {
            return;
        }
        Image received = source.acquireLatestImage();
        if (received != null) {
            if (paused) {
                received.close();
                return;
            }
            disposeLatest();
            latest = received;
            frameNumber++;
            if (readyToRead) {
                deliverFrame();
            }
            if (!closed && !paused && reader == source) {
                onFrameAvailable.run();
            }
        }
    }

    private void deliverFrame() {
        readyToRead = true;
        if (pending == null || latest == null || frameNumber < minimumFrame) {
            return;
        }
        ScreenCanvas.Frame frame = null;
        try {
            frame = new ScreenCanvas.Frame(copyImage(latest), new Rect(displayBounds));
        } catch (RuntimeException failure) {
            Log.w("ScreenRelay", "Unable to read the projected frame", failure);
        }
        complete(frame);
    }

    long nextFrameNumber() {
        return frameNumber + 1;
    }

    int[] samplePreview(Rect area, Rect excluded, long minimumFrameNumber) {
        if (latest == null || frameNumber < minimumFrameNumber || !displayBounds.contains(area)) {
            return null;
        }
        int imageWidth = latest.getWidth();
        int imageHeight = latest.getHeight();
        int screenWidth = displayBounds.width();
        int screenHeight = displayBounds.height();
        Image.Plane plane = latest.getPlanes()[0];
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        if (pixelStride != 4) {
            return null;
        }
        ByteBuffer pixels = plane.getBuffer();
        int[] xs = new int[PREVIEW_WIDTH];
        boolean[] excludedColumns = new boolean[PREVIEW_WIDTH];
        for (int column = 0; column < PREVIEW_WIDTH; column++) {
            float x = area.left + (column + 0.5f) * area.width() / PREVIEW_WIDTH;
            xs[column] = Math.min(imageWidth - 1, (int) (x * imageWidth / screenWidth)) * pixelStride;
            excludedColumns[column] = x >= excluded.left && x < excluded.right;
        }
        int[] preview = new int[PREVIEW_WIDTH * PREVIEW_HEIGHT];
        int index = 0;
        for (int row = 0; row < PREVIEW_HEIGHT; row++) {
            float y = area.top + (row + 0.5f) * area.height() / PREVIEW_HEIGHT;
            int offset = pixels.position()
                    + Math.min(imageHeight - 1, (int) (y * imageHeight / screenHeight)) * rowStride;
            boolean excludedRow = y >= excluded.top && y < excluded.bottom;
            for (int column = 0; column < xs.length; column++) {
                if (excludedRow && excludedColumns[column]) {
                    index++;
                    continue;
                }
                int at = offset + xs[column];
                if (at + 2 >= pixels.limit()) {
                    return null;
                }
                preview[index++] = (pixels.get(at) & 255) << 16
                        | (pixels.get(at + 1) & 255) << 8 | (pixels.get(at + 2) & 255);
            }
        }
        return preview;
    }

    private static Bitmap copyImage(Image image) {
        int width = image.getWidth();
        int height = image.getHeight();
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer pixels = plane.getBuffer().duplicate();
        int rowBytes = width * 4;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        if (plane.getPixelStride() != 4 || plane.getRowStride() < rowBytes) {
            bitmap.recycle();
            throw new IllegalStateException("Unexpected RGBA image layout");
        }
        if (plane.getRowStride() == rowBytes) {
            bitmap.copyPixelsFromBuffer(pixels);
            return bitmap;
        }
        ByteBuffer packed = ByteBuffer.allocate(rowBytes * height);
        int offset = pixels.position();
        for (int row = 0; row < height; row++) {
            int start = offset + row * plane.getRowStride();
            pixels.position(start).limit(start + rowBytes);
            packed.put(pixels);
            pixels.limit(pixels.capacity());
        }
        packed.flip();
        bitmap.copyPixelsFromBuffer(packed);
        return bitmap;
    }

    private void complete(ScreenCanvas.Frame frame) {
        Consumer<ScreenCanvas.Frame> callback = pending;
        cancelRequest();
        if (callback != null) {
            callback.accept(frame);
        }
    }

    void cancelRequest() {
        main.removeCallbacks(readFrame);
        main.removeCallbacks(timeout);
        pending = null;
        readyToRead = false;
    }

    void pauseFrames() {
        cancelRequest();
        if (!paused) {
            display.setSurface(null);
            paused = true;
        }
        disposeLatest();
    }

    private void disposeLatest() {
        if (latest != null) {
            latest.close();
            latest = null;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        cancelRequest();
        projection.unregisterCallback(lifecycle);
        if (display != null) {
            display.release();
        }
        disposeLatest();
        if (reader != null) {
            reader.close();
        }
        projection.stop();
    }
}

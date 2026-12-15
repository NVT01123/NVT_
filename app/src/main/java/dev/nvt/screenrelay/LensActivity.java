package dev.nvt.screenrelay;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.ViewGroup;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;

public final class LensActivity extends Activity {
    private static final int MAX_IMAGE_EDGE = 1000;
    private static final int MAX_JPEG_BYTES = 256 * 1024;
    private static final String PHOTO = "image";
    private static final String GOOGLE_IMAGES = "https://www.google.com/imghp";
    private static final String LENS_UPLOAD = "https://lens.google.com/v3/upload";
    private WebView results;
    private TextView status;
    private boolean submitted;
    private boolean failed;

    static Intent imageSearchIntent(Context context, Bitmap crop) {
        float scale = Math.min(1f, MAX_IMAGE_EDGE / (float) Math.max(crop.getWidth(), crop.getHeight()));
        int width = Math.max(1, Math.round(crop.getWidth() * scale));
        int height = Math.max(1, Math.round(crop.getHeight() * scale));
        Bitmap image = Bitmap.createScaledBitmap(crop, width, height, true);
        try {
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            for (int quality = 85; quality >= 40; quality -= 15) {
                encoded.reset();
                if (image.compress(Bitmap.CompressFormat.JPEG, quality, encoded)
                        && encoded.size() <= MAX_JPEG_BYTES) {
                    return new Intent(context, LensActivity.class)
                            .putExtra(PHOTO, encoded.toByteArray());
                }
            }
            throw new IllegalArgumentException("The selected image exceeds the upload size");
        } finally {
            if (image != crop) {
                image.recycle();
            }
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        byte[] photo = getIntent().getByteArrayExtra(PHOTO);
        if (photo == null || photo.length == 0) {
            finish();
            return;
        }
        results = new WebView(this);
        results.getSettings().setAllowFileAccess(false);
        results.getSettings().setAllowContentAccess(false);
        results.getSettings().setJavaScriptEnabled(true);
        results.getSettings().setDomStorageEnabled(true);
        results.getSettings().setUseWideViewPort(true);
        results.getSettings().setLoadWithOverviewMode(true);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setPadding(24, 24, 24, 24);
        status.setTextColor(Color.BLACK);
        status.setBackgroundColor(Color.WHITE);
        status.setText("Đang tìm hình ảnh bằng Google Lens…");
        submitted = state != null && state.getBoolean("submitted");
        results.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !"https".equals(request.getUrl().getScheme());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (failed) {
                    return;
                }
                Uri page = Uri.parse(url);
                boolean landing = isGoogleImages(page);
                if (landing && !submitted) {
                    submitted = true;
                    status.setVisibility(View.VISIBLE);
                    view.evaluateJavascript(submissionScript(photo), null);
                } else if (!landing) {
                    // Google may display its own consent screen before returning to Images.
                    status.setVisibility(View.GONE);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    showError(request.getUrl(), Integer.toString(error.getErrorCode()));
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                    WebResourceResponse response) {
                if (request.isForMainFrame()) {
                    showError(request.getUrl(), Integer.toString(response.getStatusCode()));
                }
            }
        });
        FrameLayout container = new FrameLayout(this);
        container.addView(results, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(status, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(container);
        if (state == null || results.restoreState(state) == null) {
            submitted = false;
            results.loadUrl(GOOGLE_IMAGES);
        }
    }

    private static boolean isGoogleImages(Uri page) {
        return "https".equals(page.getScheme()) && "www.google.com".equals(page.getHost())
                && "/imghp".equals(page.getPath());
    }

    private static String submissionScript(byte[] photo) {
        return """
                (() => {
                  if (location.origin !== 'https://www.google.com' || location.pathname !== '/imghp') return;
                  const bytes = Uint8Array.from(atob('%s'), char => char.charCodeAt(0));
                  const item = new File([bytes], 'selection.jpg', {type: 'image/jpeg'});
                  const transfer = new DataTransfer();
                  transfer.items.add(item);
                  const form = document.createElement('form');
                  form.action = '%s';
                  form.method = 'POST';
                  form.enctype = 'multipart/form-data';
                  form.hidden = true;
                  const input = document.createElement('input');
                  input.type = 'file';
                  input.name = 'encoded_image';
                  input.files = transfer.files;
                  form.appendChild(input);
                  document.body.appendChild(form);
                  form.submit();
                })();
                """.formatted(Base64.encodeToString(photo, Base64.NO_WRAP), LENS_UPLOAD);
    }

    private void showError(Uri page, String code) {
        failed = true;
        Log.w("ScreenRelay", "Google image search " + code + " at " + page.getHost() + page.getPath());
        status.setText("403".equals(code) ? "Google Lens từ chối yêu cầu tải ảnh (403)."
                : "Chưa tải được kết quả Google Lens (" + code + ").");
        status.setVisibility(View.VISIBLE);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("submitted", submitted);
        if (results != null) {
            results.saveState(state);
        }
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        if (results != null) {
            ((ViewGroup) results.getParent()).removeView(results);
            results.destroy();
            results = null;
        }
        super.onDestroy();
    }
}

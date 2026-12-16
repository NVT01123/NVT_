package dev.nvt.screenrelay;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;

final class LensContent extends FrameLayout {
    private static final int MAX_IMAGE_EDGE = 1000;
    private static final int MAX_JPEG_BYTES = 256 * 1024;
    private static final String GOOGLE_IMAGES = "https://www.google.com/imghp";
    private static final String LENS_UPLOAD = "https://lens.google.com/v3/upload";
    private WebView results;
    private final TextView status;
    private boolean submitted;
    private int resultsRoot = -1;
    private boolean failed;

    static byte[] encode(Bitmap crop) {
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
                    return encoded.toByteArray();
                }
            }
            throw new IllegalArgumentException("The selected image exceeds the upload size");
        } finally {
            if (image != crop) {
                image.recycle();
            }
        }
    }

    LensContent(Context context) {
        super(context);
        status = new TextView(context);
        status.setGravity(Gravity.CENTER);
        status.setPadding(24, 0, 24, 0);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        status.setTextColor(dark ? Color.WHITE : 0xff222a3c);
        status.setBackgroundColor(dark ? 0xff202532 : 0xfff5f7ff);
        status.setText("Đang tìm hình ảnh bằng Google Lens…");
        addView(status);
    }

    void showFailure(String message) {
        failed = true;
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    void load(byte[] photo) {
        results = new WebView(getContext());
        addView(results, 0);
        results.getSettings().setAllowFileAccess(false);
        results.getSettings().setAllowContentAccess(false);
        results.getSettings().setJavaScriptEnabled(true);
        results.getSettings().setDomStorageEnabled(true);
        results.getSettings().setUseWideViewPort(true);
        results.getSettings().setLoadWithOverviewMode(true);
        results.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !"https".equals(request.getUrl().getScheme());
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                rememberResultsRoot(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (failed) {
                    return;
                }
                rememberResultsRoot(view, url);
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
        results.loadUrl(GOOGLE_IMAGES);
    }

    private void rememberResultsRoot(WebView view, String url) {
        if (!submitted || resultsRoot >= 0 || failed || url == null || view != results) {
            return;
        }
        // The initial Images page, consent and POST are not user navigation.
        Uri page = Uri.parse(url);
        if ("https".equals(page.getScheme()) && !isGoogleImages(page)
                && !"consent.google.com".equals(page.getHost())
                && !("lens.google.com".equals(page.getHost()) && "/v3/upload".equals(page.getPath()))) {
            resultsRoot = view.copyBackForwardList().getCurrentIndex();
        }
    }

    boolean canGoBack() {
        return results != null && resultsRoot >= 0 && results.canGoBack()
                && results.copyBackForwardList().getCurrentIndex() > resultsRoot;
    }

    boolean goBack() {
        if (!canGoBack()) {
            return false;
        }
        failed = false;
        status.setVisibility(View.GONE);
        results.goBack();
        return true;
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
        Log.w("ScreenRelay", "Google image search " + code + " at " + page.getHost());
        showFailure("403".equals(code) ? "Google Lens từ chối yêu cầu tải ảnh (403)."
                : "Chưa tải được kết quả Google Lens (" + code + ").");
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        failed = true;
        if (results != null) {
            results.stopLoading();
            removeView(results);
            results.destroy();
            results = null;
        }
    }
}

package dev.nvt.screenrelay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

public final class TriggerActivity extends Activity {
    private static final int REQUEST_CAPTURE = 1;
    private static final int REQUEST_OVERLAY = 2;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && state.getBoolean("waitingForResult")) {
            waitingForResult = true;
        } else if (ScreenService.toggleActiveTools()) {
            finish();
        } else if (Settings.canDrawOverlays(this)) {
            requestCapture();
        } else {
            explainOverlay();
        }
    }

    private boolean waitingForResult;

    private void explainOverlay() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.app_name)
                .setMessage("Cho phép Screen Relay hiển thị trên ứng dụng khác để đặt thanh công cụ và bản dịch lên màn hình.")
                .setPositiveButton("Mở cài đặt", (dialog, which) -> launchForResult(
                        new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())), REQUEST_OVERLAY))
                .setNegativeButton("Đóng", (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private void requestCapture() {
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        launchForResult(manager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()), REQUEST_CAPTURE);
    }

    @SuppressWarnings("deprecation")
    private void launchForResult(Intent intent, int requestCode) {
        try {
            waitingForResult = true;
            startActivityForResult(intent, requestCode);
        } catch (ActivityNotFoundException failure) {
            Toast.makeText(this, "Không mở được cài đặt chia sẻ màn hình.", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("waitingForResult", waitingForResult);
        super.onSaveInstanceState(state);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        waitingForResult = false;
        if (requestCode == REQUEST_OVERLAY && Settings.canDrawOverlays(this)) {
            requestCapture();
            return;
        }
        if (requestCode == REQUEST_CAPTURE && resultCode == RESULT_OK && data != null) {
            try {
                ScreenService.start(this, data);
            } catch (IllegalStateException | SecurityException failure) {
                Toast.makeText(this, "Không bắt đầu được phiên chia sẻ màn hình.", Toast.LENGTH_LONG).show();
            }
        }
        finish();
    }
}

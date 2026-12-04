package app.stillframe.android;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.CameraPreview;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;

import java.util.Collections;

import static app.stillframe.android.StillframeUi.FULL;
import static app.stillframe.android.StillframeUi.WRAP;
import static app.stillframe.android.StillframeUi.Style;

public final class FrameQrScannerActivity extends Activity {
    static final String FRIEND_CODE = "friendCode";
    private static final int CAMERA_PERMISSION = 51;
    private DecoratedBarcodeView scanner;
    private TextView message;
    private boolean permissionRequested;
    private boolean resumed;
    private boolean previewStarted;
    private boolean invalidCodeShown;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) permissionRequested = saved.getBoolean("permissionRequested");
        StillframeUi ui = new StillframeUi(this);
        ui.setupWindow(getWindow());
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.color(R.color.background));
        ui.insets(root, keyboard -> {});

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(ui.dp(4), ui.dp(3), ui.dp(12), ui.dp(3));
        ImageButton back = ui.iconButton(R.drawable.ic_back, "Back to pairing", this::finish);
        toolbar.addView(back, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        toolbar.addView(ui.heading(getString(R.string.scan_frame_qr), 22), new LinearLayout.LayoutParams(0, WRAP, 1));
        root.addView(toolbar);

        scanner = new DecoratedBarcodeView(this);
        scanner.getStatusView().setVisibility(View.GONE);
        scanner.setKeepScreenOn(true);
        scanner.setDecoderFactory(new DefaultDecoderFactory(Collections.singletonList(BarcodeFormat.QR_CODE)));
        scanner.decodeContinuous(result -> readCode(result.getText()));
        scanner.getBarcodeView().addStateListener(new CameraPreview.StateListener() {
            @Override public void previewSized() {}
            @Override public void previewStarted() {}
            @Override public void previewStopped() {}
            @Override public void cameraClosed() {}
            @Override public void cameraError(Exception error) {
                if (resumed) showManualFallback(R.string.scan_frame_camera_unavailable);
            }
        });
        root.addView(scanner, new LinearLayout.LayoutParams(FULL, 0, 1));

        LinearLayout actions = ui.column();
        int gutter = ui.gutter(540);
        actions.setPadding(gutter, ui.dp(10), gutter, ui.dp(10));
        message = ui.label(getString(R.string.scan_frame_hint), 15, R.color.ink);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(actions, message, 0);
        ui.add(actions, ui.button("Enter code manually", Style.OUTLINE, this::finish), 8);
        root.addView(actions);
        setContentView(root);
        root.requestApplyInsets();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            showManualFallback(R.string.scan_frame_camera_unavailable);
        } else if (hasPermission()) {
            startPreview();
        } else if (!permissionRequested) {
            permissionRequested = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        } else {
            showManualFallback(R.string.scan_frame_permission);
        }
    }

    @Override protected void onPause() {
        resumed = false;
        if (previewStarted) {
            scanner.pauseAndWait();
            previewStarted = false;
        }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("permissionRequested", permissionRequested);
        super.onSaveInstanceState(out);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != CAMERA_PERMISSION) return;
        if (hasPermission()) startPreview();
        else showManualFallback(R.string.scan_frame_permission);
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void startPreview() {
        if (!resumed || previewStarted) return;
        scanner.setVisibility(View.VISIBLE);
        message.setText(R.string.scan_frame_hint);
        invalidCodeShown = false;
        previewStarted = true;
        scanner.resume();
    }

    private void showManualFallback(int reason) {
        scanner.setVisibility(View.INVISIBLE);
        message.setText(reason);
    }

    private void readCode(String payload) {
        if (!resumed || isFinishing()) return;
        String code = FrameoQr.readFriendCode(payload);
        if (code == null) {
            if (!invalidCodeShown) {
                invalidCodeShown = true;
                message.setText(R.string.scan_frame_invalid);
            }
            return;
        }
        setResult(RESULT_OK, new Intent().putExtra(FRIEND_CODE, code));
        finish();
    }
}

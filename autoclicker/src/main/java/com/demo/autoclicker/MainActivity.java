package com.demo.autoclicker;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Setup screen: permissions, then start the floating sensor + tap overlay. */
public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 1;
    private static final int REQ_NOTIF = 2;

    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = dp(20);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Auto Clicker Sensor");
        title.setTextSize(26);
        title.setTextColor(Color.BLACK);
        box.addView(title);

        TextView how = new TextView(this);
        how.setText("1) Payagan ang overlay.\n"
                + "2) I-on ang Accessibility ng app na ito.\n"
                + "3) Pindutin ang Simulan, tapos buksan ang Tawid Chicken.\n"
                + "4) I-drag ang SENSOR (dilaw na kahon) sa lane at ang TAP (berde) sa GO button.\n"
                + "5) Pindutin ang LOCK kapag WALANG kotse sa sensor. "
                + "Kapag may dumaan na kotse at lumampas na, pipindutin ng TAP ang GO.\n"
                + "6) EDIT para ilipat ulit, ✕ para ihinto.");
        how.setTextSize(15);
        how.setPadding(0, dp(10), 0, dp(10));
        box.addView(how);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, 0, 0, dp(10));
        box.addView(status);

        box.addView(button("1. Payagan ang overlay", v ->
                startActivity(new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())))));

        box.addView(button("2. Buksan ang Accessibility settings", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));

        box.addView(button("3. Simulan ang sensor overlay", v -> start()));

        box.addView(button("Ihinto", v ->
                stopService(new Intent(this, OverlayService.class))));

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    // ⚠️ FIX: must be public — Activity.onWindowFocusChanged() is public
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refreshStatus();
    }

    private void refreshStatus() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean acc = ClickService.instance != null;

        status.setText("Overlay: " + (overlay ? "OK" : "hindi pa")
                + "\nAccessibility: " + (acc ? "OK" : "hindi pa"));
    }

    private void start() {

        if (!Settings.canDrawOverlays(this)) {
            status.setText("Payagan muna ang overlay (hakbang 1).");
            return;
        }

        if (ClickService.instance == null) {
            status.setText("I-on muna ang Accessibility (hakbang 2).");
            return;
        }

        // POST_NOTIFICATIONS on Android 13+ — request FIRST, launch capture AFTER
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIF
            );
            return;
        }

        launchCapture();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == REQ_NOTIF) {
            // Whether granted or denied, continue — notification is optional on 13+
            launchCapture();
        }
    }

    private void launchCapture() {
        MediaProjectionManager mpm =
                getSystemService(MediaProjectionManager.class);

        startActivityForResult(
                mpm.createScreenCaptureIntent(),
                REQ_CAPTURE
        );
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode != REQ_CAPTURE) return;

        if (resultCode != RESULT_OK || data == null) {
            status.setText("Kailangan ang screen capture para makita ng sensor ang mga kotse.");
            return;
        }

        Intent svc = new Intent(this, OverlayService.class)
                .putExtra("code", resultCode)
                .putExtra("data", data);

        startForegroundService(svc);

        status.setText("Tumatakbo na. Buksan ang Tawid Chicken.");
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
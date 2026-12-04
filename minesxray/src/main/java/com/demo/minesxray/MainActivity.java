package com.demo.minesxray;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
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

/** Setup screen: overlay permission, then screen capture, then the floating X-ray map. */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Mines X-ray");
        title.setTextSize(26);
        title.setTextColor(Color.BLACK);
        box.addView(title);

        TextView how = new TextView(this);
        how.setText("Panturo para sa presentation (client-side vs server-side).\n\n"
                + "1) Payagan ang overlay.\n"
                + "2) Simulan ang scanner → piliin ang BUONG SCREEN.\n"
                + "3) Buksan ang Minahan Demo, i-ON ang 'Presentation leak', at START.\n"
                + "4) Babasahin ng overlay ang leak at ipapakita kung nasaan ang bomba.\n\n"
                + "Gumagana lang ito dahil ang DEMO natin ang sadyang naglalabas ng bomba sa screen. "
                + "Sa totoong laro (server-side), walang leak kaya WALANG makikita — iyan ang aral.");
        how.setTextSize(15);
        how.setPadding(0, dp(10), 0, dp(10));
        box.addView(how);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, 0, 0, dp(10));
        box.addView(status);

        box.addView(button("1. Payagan ang overlay", v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())))));
        box.addView(button("2. Simulan ang scanner", v -> start()));
        box.addView(button("Ihinto", v -> stopService(new Intent(this, ScanService.class))));

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        status.setText("Overlay: " + (Settings.canDrawOverlays(this) ? "OK" : "hindi pa"));
    }

    private void start() {
        if (!Settings.canDrawOverlays(this)) { status.setText("Payagan muna ang overlay (hakbang 1)."); return; }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) { status.setText("Kailangan ang screen capture."); return; }
        Intent svc = new Intent(this, ScanService.class).putExtra("code", resultCode).putExtra("data", data);
        startForegroundService(svc);
        status.setText("Tumatakbo. Buksan ang Minahan Demo at i-ON ang Presentation leak.");
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}

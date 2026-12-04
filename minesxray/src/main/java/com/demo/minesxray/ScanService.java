package com.demo.minesxray;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;

/**
 * Reads the Minahan demo's deliberate on-screen "leak" bar via screen capture and
 * shows a floating 5x5 map of where the bombs are. Works ONLY because our own demo
 * leaks the layout on screen; a real server-side game shows nothing here.
 */
public class ScanService extends Service {
    private WindowManager wm;
    private LinearLayout panel;
    private TextView header;
    private TextView[] cells = new TextView[25];
    private WindowManager.LayoutParams lp;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int screenW, screenH;
    private int miss = 0;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;

        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("xray", "Mines X-ray", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "xray")
                .setContentTitle("Mines X-ray")
                .setContentText("Binabasa ang screen")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);

        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        projection = mpm.getMediaProjection(intent.getIntExtra("code", 0), (Intent) intent.getParcelableExtra("data"));
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        wm = getSystemService(WindowManager.class);
        buildPanel();
        setupCapture();
        return START_NOT_STICKY;
    }

    // ---------- floating 5x5 panel ----------
    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF01b2a5c);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(2), 0xFFf4b62a);
        panel.setBackground(bg);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        header = new TextView(this);
        header.setText("Mines X-ray");
        header.setTextColor(Color.WHITE);
        header.setTextSize(13);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, -2, 1);
        top.addView(header, hlp);
        TextView close = new TextView(this);
        close.setText("  ✕  ");
        close.setTextColor(0xFFff8a8a);
        close.setTextSize(15);
        close.setOnClickListener(v -> stopSelf());
        top.addView(close);
        panel.addView(top);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(5);
        grid.setRowCount(5);
        int c = dp(34);
        for (int i = 0; i < 25; i++) {
            TextView t = new TextView(this);
            t.setWidth(c); t.setHeight(c);
            t.setGravity(Gravity.CENTER);
            t.setTextSize(16);
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(6));
            d.setColor(0xFF2f4793);
            t.setBackground(d);
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.setMargins(dp(2), dp(2), dp(2), dp(2));
            grid.addView(t, glp);
            cells[i] = t;
        }
        panel.addView(grid);

        TextView hint = new TextView(this);
        hint.setText("I-drag. Basa mula sa leak ng demo.");
        hint.setTextColor(0xFF9fb0e6);
        hint.setTextSize(10);
        hint.setPadding(0, dp(6), 0, 0);
        panel.addView(hint);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(12); lp.y = dp(90);
        lp.alpha = 0.95f;
        wm.addView(panel, lp);
        makeDraggable(panel);
    }

    private void makeDraggable(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; int sx, sy;
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: dx = e.getRawX(); dy = e.getRawY(); sx = lp.x; sy = lp.y; return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = sx + Math.round(e.getRawX() - dx);
                        lp.y = sy + Math.round(e.getRawY() - dy);
                        wm.updateViewLayout(panel, lp); return true;
                }
                return false;
            }
        });
    }

    private void show(boolean[] bombs) {
        for (int i = 0; i < 25; i++) {
            GradientDrawable d = (GradientDrawable) cells[i].getBackground();
            if (bombs == null) { cells[i].setText(""); d.setColor(0xFF2f4793); }
            else if (bombs[i]) { cells[i].setText("💣"); d.setColor(0xFF7a1f2a); }
            else { cells[i].setText("🪙"); d.setColor(0xFF2a6a3a); }
        }
        header.setText(bombs == null ? "Walang leak — server-side / OFF" : "BOMBA (mula sa leak)");
    }

    // ---------- capture + decode ----------
    private void setupCapture() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels; screenH = dm.heightPixels;

        thread = new HandlerThread("cap");
        thread.start();
        Handler bg = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(ScanService.this::stopSelf); }
        }, main);

        reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> {
            Image img = r.acquireLatestImage();
            if (img == null) return;
            try { decode(img); } finally { img.close(); }
        }, bg);
        display = projection.createVirtualDisplay("xray", screenW, screenH, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
    }

    /**
     * Scan the top ~30% for the leak bar: a row whose 25 cell-centres are mostly
     * strong red (bomb) or strong green (safe). Robust to status bar / screen edges.
     */
    private void decode(Image img) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer buf = p.getBuffer();
        int ps = p.getPixelStride(), rs = p.getRowStride();
        int w = screenW, h = screenH;
        int yMax = (int) (h * 0.3);

        for (int y = 0; y < yMax; y++) {
            int red = 0, green = 0;
            int[] kind = new int[25]; // 1=red,2=green,0=other
            for (int i = 0; i < 25; i++) {
                int x = (int) (w * 0.04 + (i + 0.5) / 25.0 * (w * 0.92));
                int k = classify(buf, ps, rs, x, y);
                kind[i] = k;
                if (k == 1) red++; else if (k == 2) green++;
            }
            if (red + green >= 20) { // this row is the leak bar
                boolean[] bombs = new boolean[25];
                for (int i = 0; i < 25; i++) bombs[i] = kind[i] == 1;
                miss = 0;
                main.post(() -> show(bombs));
                return;
            }
        }
        if (++miss > 6) main.post(() -> show(null)); // no leak found for a while
    }

    /** 0 = other, 1 = red (bomb), 2 = green (safe). */
    private int classify(ByteBuffer b, int ps, int rs, int x, int y) {
        int i = y * rs + x * ps;
        int r = b.get(i) & 255, g = b.get(i + 1) & 255, bl = b.get(i + 2) & 255;
        if (r > 120 && g < 110 && bl < 110) return 1;      // strong red
        if (g > 100 && r < 130 && bl < 120) return 2;      // strong green
        return 0;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (panel != null) try { wm.removeView(panel); } catch (Exception ignored) { }
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}

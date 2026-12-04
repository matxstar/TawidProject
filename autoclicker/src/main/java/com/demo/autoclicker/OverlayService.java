package com.demo.autoclicker;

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
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;

/**
 * Floating SENSOR box + TAP circle + small control bar.
 * The sensor watches the pixels under it (screen capture). When something
 * passes through it and then leaves, the TAP point is tapped after the chosen delay.
 */
public class OverlayService extends Service {
    private static final long[] DELAYS = {0, 50, 100, 250};

    private WindowManager wm;
    private View sensor, target;
    private LinearLayout bar;
    private TextView stateTv;
    private Button lockBtn, delayBtn;
    private WindowManager.LayoutParams sp, tp, bp;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int sensorPx, targetPx;
    private volatile int sensX, sensY, tapX, tapY; // screen pixels
    private volatile boolean locked, needBase;
    private int[] base;          // baseline colour of the empty road under the sensor
    private boolean seen, lastHit;
    private int delayIdx = 1;
    private int taps;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (projection != null || intent == null) return START_NOT_STICKY;

        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("sensor", "Auto Clicker Sensor", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "sensor")
                .setContentTitle("Auto Clicker Sensor")
                .setContentText("Nagbabantay ang sensor")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);

        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        wm = getSystemService(WindowManager.class);
        setupOverlay();
        setupCapture();
        return START_NOT_STICKY;
    }

    // ---------- overlay views ----------
    private WindowManager.LayoutParams params(int w, int h, int x, int y) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = x;
        p.y = y;
        p.alpha = 0.75f;
        return p;
    }

    private void setupOverlay() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        sensorPx = dp(64);
        targetPx = dp(64);

        sensor = new View(this);
        sensor.setBackground(sensorBg(Color.YELLOW));
        sp = params(sensorPx, sensorPx, dm.widthPixels / 2 - sensorPx / 2, dm.heightPixels / 4);
        wm.addView(sensor, sp);
        makeDraggable(sensor, sp);

        TextView t = new TextView(this);
        t.setText("TAP");
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xAA2EAD5B);
        circle.setStroke(dp(3), Color.WHITE);
        t.setBackground(circle);
        target = t;
        tp = params(targetPx, targetPx, dm.widthPixels - targetPx - dp(24), dm.heightPixels - targetPx - dp(140));
        wm.addView(target, tp);
        makeDraggable(target, tp);

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xDD17181C);
        bg.setCornerRadius(dp(12));
        bar.setBackground(bg);
        stateTv = new TextView(this);
        stateTv.setTextColor(Color.WHITE);
        stateTv.setText("EDIT");
        stateTv.setPadding(0, 0, dp(8), 0);
        bar.addView(stateTv);
        lockBtn = smallButton("LOCK", v -> toggleLock());
        delayBtn = smallButton(DELAYS[delayIdx] + "ms", v -> {
            delayIdx = (delayIdx + 1) % DELAYS.length;
            delayBtn.setText(DELAYS[delayIdx] + "ms");
        });
        bar.addView(lockBtn);
        bar.addView(delayBtn);
        bar.addView(smallButton("✕", v -> stopSelf()));
        bp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, dp(12), dp(60));
        wm.addView(bar, bp);
        makeDraggable(bar, bp);

        main.postDelayed(this::readPositions, 300);
    }

    private GradientDrawable sensorBg(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setStroke(dp(3), color, dp(8), dp(5));
        d.setCornerRadius(dp(6));
        return d;
    }

    private Button smallButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setOnClickListener(l);
        return b;
    }

    private void makeDraggable(View v, WindowManager.LayoutParams p) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = p.x; startY = p.y; moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (Math.abs(dx) + Math.abs(dy) > dp(4)) moved = true;
                        if (moved) {
                            p.x = startX + Math.round(dx);
                            p.y = startY + Math.round(dy);
                            wm.updateViewLayout(v, p);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        readPositions();
                        return moved;
                }
                return false;
            }
        });
    }

    private void readPositions() {
        int[] a = new int[2];
        sensor.getLocationOnScreen(a);
        sensX = a[0]; sensY = a[1];
        target.getLocationOnScreen(a);
        tapX = a[0] + targetPx / 2; tapY = a[1] + targetPx / 2;
    }

    private void toggleLock() {
        locked = !locked;
        int touch = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (locked) { sp.flags |= touch; tp.flags |= touch; } else { sp.flags &= ~touch; tp.flags &= ~touch; }
        wm.updateViewLayout(sensor, sp);
        wm.updateViewLayout(target, tp);
        readPositions();
        seen = false;
        needBase = locked;
        lockBtn.setText(locked ? "EDIT" : "LOCK");
        stateTv.setText(locked ? "Nagbabantay" : "EDIT");
    }

    // ---------- screen capture + detection ----------
    private void setupCapture() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        int w = dm.widthPixels, h = dm.heightPixels;

        thread = new HandlerThread("capture");
        thread.start();
        Handler bg = new Handler(thread.getLooper());

        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() { main.post(OverlayService.this::stopSelf); }
        }, main);

        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> {
            Image img = r.acquireLatestImage();
            if (img == null) return;
            try { analyze(img, w, h); } finally { img.close(); }
        }, bg);
        display = projection.createVirtualDisplay("sensor", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
    }

    /** Runs on the capture thread for every new frame. */
    private void analyze(Image img, int w, int h) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int ps = plane.getPixelStride(), rs = plane.getRowStride();
        int inset = sensorPx / 5; // skip the dashed border of our own box
        int x0 = Math.max(0, sensX + inset), y0 = Math.max(0, sensY + inset);
        int x1 = Math.min(w - 1, sensX + sensorPx - inset), y1 = Math.min(h - 1, sensY + sensorPx - inset);
        if (x1 <= x0 || y1 <= y0) return;

        if (needBase) { // remember what the empty road looks like
            long r = 0, g = 0, b = 0; int n = 0;
            for (int y = y0; y < y1; y += 3) for (int x = x0; x < x1; x += 3) {
                int i = y * rs + x * ps;
                r += buf.get(i) & 255; g += buf.get(i + 1) & 255; b += buf.get(i + 2) & 255; n++;
            }
            base = new int[]{(int) (r / n), (int) (g / n), (int) (b / n)};
            needBase = false;
            return;
        }
        if (!locked || base == null) return;

        int n = 0, diff = 0;
        for (int y = y0; y < y1; y += 3) for (int x = x0; x < x1; x += 3) {
            int i = y * rs + x * ps;
            int d = Math.abs((buf.get(i) & 255) - base[0]) + Math.abs((buf.get(i + 1) & 255) - base[1])
                    + Math.abs((buf.get(i + 2) & 255) - base[2]);
            if (d > 60) diff++;
            n++;
        }
        boolean hit = diff > n / 4; // something covers a quarter of the box

        if (hit != lastHit) {
            lastHit = hit;
            main.post(() -> sensor.setBackground(sensorBg(hit ? Color.RED : Color.YELLOW)));
        }
        if (hit) {
            seen = true;
        } else if (seen) { // car has passed: tap after the chosen delay
            seen = false;
            main.postDelayed(this::fireTap, DELAYS[delayIdx]);
        }
    }

    private void fireTap() {
        ClickService cs = ClickService.instance;
        if (cs == null) { stateTv.setText("I-on ang Accessibility"); return; }
        cs.tap(tapX, tapY);
        taps++;
        stateTv.setText("TAP #" + taps);
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        for (View v : new View[]{sensor, target, bar}) {
            if (v != null) try { wm.removeView(v); } catch (Exception ignored) { }
        }
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}

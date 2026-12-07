package com.demo.autoclicker;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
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
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Floating SENSOR boxes (add as many as you like with +) + one TAP circle + a two-row control bar.
 * When a car has passed through any sensor and ALL sensors are clear again, the TAP point
 * is tapped (1, 2, 3, 5 or 10 times) after the chosen delay.
 * The last setup (sensor/TAP positions, delay, click count) is saved and restored.
 */
public class OverlayService extends Service {
    private static final long[] DELAYS = {0, 50, 100, 250};
    private static final int[] COUNTS = {1, 2, 3, 5, 10};
    private static final long TAP_GAP = 400; // ms between clicks of one trigger
    private static final int MAX_SENSORS = 8;
    private static final String PREFS = "setup";

    /** One yellow box. */
    private static class Sensor {
        View view;
        WindowManager.LayoutParams lp;
        volatile int x, y;   // screen pixels
        int[] base;          // colour of the empty road (capture thread only)
        boolean lastHit;     // capture thread only
    }

    private WindowManager wm;
    private final CopyOnWriteArrayList<Sensor> sensors = new CopyOnWriteArrayList<>();
    private View target;
    private LinearLayout bar;
    private TextView stateTv;
    private Button lockBtn, delayBtn, countBtn;
    private WindowManager.LayoutParams tp, bp;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int sensorPx, targetPx;
    private volatile int tapX, tapY; // screen pixels
    private volatile boolean locked, needBase;
    private boolean seen;
    private int delayIdx = 1;
    private int countIdx = 0;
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
        p.alpha = 0.75f; // Android 12+ blocks taps through overlays that are more opaque than 0.8
        return p;
    }

    private void setupOverlay() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        sensorPx = dp(64);
        targetPx = dp(64);

        // ---- load the previous setup (if any) ----
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        delayIdx = Math.min(prefs.getInt("delay", 1), DELAYS.length - 1);
        countIdx = Math.min(prefs.getInt("count", 0), COUNTS.length - 1);
        int saved = prefs.getInt("n", 0);
        if (saved > 0) {
            for (int i = 0; i < saved; i++) {
                addSensor();
                Sensor s = sensors.get(sensors.size() - 1);
                s.lp.x = prefs.getInt("sx" + i, s.lp.x);
                s.lp.y = prefs.getInt("sy" + i, s.lp.y);
                wm.updateViewLayout(s.view, s.lp);
            }
        } else {
            addSensor();
        }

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
        tp.x = prefs.getInt("tx", tp.x);
        tp.y = prefs.getInt("ty", tp.y);
        wm.addView(target, tp);
        makeDraggable(target, tp);

        // ---- control bar: two rows so it always fits the screen ----
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xDD17181C);
        bg.setCornerRadius(dp(12));
        bar.setBackground(bg);

        stateTv = new TextView(this);
        stateTv.setTextColor(Color.WHITE);
        stateTv.setPadding(0, 0, dp(6), 0);

        lockBtn = smallButton("LOCK", v -> toggleLock());
        delayBtn = smallButton(DELAYS[delayIdx] + "ms", v -> {
            delayIdx = (delayIdx + 1) % DELAYS.length;
            delayBtn.setText(DELAYS[delayIdx] + "ms");
            saveSetup();
        });
        countBtn = smallButton("×" + COUNTS[countIdx], v -> {
            countIdx = (countIdx + 1) % COUNTS.length;
            countBtn.setText("×" + COUNTS[countIdx]);
            saveSetup();
        });

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.addView(stateTv);
        row1.addView(lockBtn);
        row1.addView(smallButton("＋", v -> { if (!locked) { addSensor(); saveSetup(); } }));
        row1.addView(smallButton("－", v -> { if (!locked) { removeSensor(); saveSetup(); } }));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.addView(delayBtn);
        row2.addView(countBtn);
        row2.addView(smallButton("✕", v -> stopSelf()));

        bar.addView(row1);
        bar.addView(row2);

        bp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, dp(12), dp(60));
        wm.addView(bar, bp);
        makeDraggable(bar, bp);
        showState();

        main.postDelayed(this::readPositions, 300);
    }

    private void addSensor() {
        if (sensors.size() >= MAX_SENSORS) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int i = sensors.size();
        Sensor s = new Sensor();
        s.view = new View(this);
        s.view.setBackground(sensorBg(Color.YELLOW));
        s.lp = params(sensorPx, sensorPx,
                dm.widthPixels / 2 - sensorPx / 2 + (i % 3 - 1) * dp(72),
                dm.heightPixels / 4 + (i / 3) * dp(80));
        wm.addView(s.view, s.lp);
        makeDraggable(s.view, s.lp);
        sensors.add(s);
        main.postDelayed(this::readPositions, 100);
        if (stateTv != null) showState();
    }

    private void removeSensor() {
        if (sensors.size() <= 1) return;
        Sensor s = sensors.remove(sensors.size() - 1);
        try { wm.removeView(s.view); } catch (Exception ignored) { }
        showState();
    }

    private void showState() {
        stateTv.setText((locked ? "Nagbabantay" : "EDIT") + " · " + sensors.size() + " sensor");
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
                        if (moved) saveSetup();
                        return moved;
                }
                return false;
            }
        });
    }

    private void readPositions() {
        int[] a = new int[2];
        for (Sensor s : sensors) {
            s.view.getLocationOnScreen(a);
            s.x = a[0]; s.y = a[1];
        }
        if (target != null) {
            target.getLocationOnScreen(a);
            tapX = a[0] + targetPx / 2; tapY = a[1] + targetPx / 2;
        }
    }

    private void toggleLock() {
        locked = !locked;
        int touch = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        for (Sensor s : sensors) {
            if (locked) s.lp.flags |= touch; else s.lp.flags &= ~touch;
            wm.updateViewLayout(s.view, s.lp);
        }
        if (locked) tp.flags |= touch; else tp.flags &= ~touch;
        wm.updateViewLayout(target, tp);
        readPositions();
        seen = false;
        needBase = locked;
        lockBtn.setText(locked ? "EDIT" : "LOCK");
        saveSetup();
        showState();
    }

    /** Remembers sensor/TAP positions, delay and click count for next time. */
    private void saveSetup() {
        if (tp == null) return;
        SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        e.putInt("n", sensors.size());
        for (int i = 0; i < sensors.size(); i++) {
            e.putInt("sx" + i, sensors.get(i).lp.x);
            e.putInt("sy" + i, sensors.get(i).lp.y);
        }
        e.putInt("tx", tp.x);
        e.putInt("ty", tp.y);
        e.putInt("delay", delayIdx);
        e.putInt("count", countIdx);
        e.apply();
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

        if (needBase) { // remember what the empty road looks like under every sensor
            for (Sensor s : sensors) s.base = average(buf, ps, rs, s, inset, w, h);
            needBase = false;
            return;
        }
        if (!locked) return;

        boolean anyHit = false;
        for (Sensor s : sensors) {
            if (s.base == null) continue;
            boolean hit = covered(buf, ps, rs, s, inset, w, h);
            if (hit) anyHit = true;
            if (hit != s.lastHit) {
                s.lastHit = hit;
                final View v = s.view;
                main.post(() -> v.setBackground(sensorBg(hit ? Color.RED : Color.YELLOW)));
            }
        }
        if (anyHit) {
            seen = true;
        } else if (seen) { // a car went through and every sensor is clear: tap
            seen = false;
            main.postDelayed(this::fireTap, DELAYS[delayIdx]);
        }
    }

    private int[] average(ByteBuffer buf, int ps, int rs, Sensor s, int inset, int w, int h) {
        int x0 = Math.max(0, s.x + inset), y0 = Math.max(0, s.y + inset);
        int x1 = Math.min(w - 1, s.x + sensorPx - inset), y1 = Math.min(h - 1, s.y + sensorPx - inset);
        if (x1 <= x0 || y1 <= y0) return null;
        long r = 0, g = 0, b = 0; int n = 0;
        for (int y = y0; y < y1; y += 3) for (int x = x0; x < x1; x += 3) {
            int i = y * rs + x * ps;
            r += buf.get(i) & 255; g += buf.get(i + 1) & 255; b += buf.get(i + 2) & 255; n++;
        }
        return new int[]{(int) (r / n), (int) (g / n), (int) (b / n)};
    }

    private boolean covered(ByteBuffer buf, int ps, int rs, Sensor s, int inset, int w, int h) {
        int x0 = Math.max(0, s.x + inset), y0 = Math.max(0, s.y + inset);
        int x1 = Math.min(w - 1, s.x + sensorPx - inset), y1 = Math.min(h - 1, s.y + sensorPx - inset);
        if (x1 <= x0 || y1 <= y0) return false;
        int n = 0, diff = 0;
        for (int y = y0; y < y1; y += 3) for (int x = x0; x < x1; x += 3) {
            int i = y * rs + x * ps;
            int d = Math.abs((buf.get(i) & 255) - s.base[0]) + Math.abs((buf.get(i + 1) & 255) - s.base[1])
                    + Math.abs((buf.get(i + 2) & 255) - s.base[2]);
            if (d > 60) diff++;
            n++;
        }
        return diff > n / 4; // something covers a quarter of the box
    }

    /** One trigger = COUNTS[countIdx] taps, TAP_GAP ms apart. */
    private void fireTap() {
        final ClickService cs = ClickService.instance;
        if (cs == null) { stateTv.setText("I-on ang Accessibility"); return; }
        final int n = COUNTS[countIdx];
        for (int i = 0; i < n; i++) {
            main.postDelayed(() -> cs.tap(tapX, tapY), i * TAP_GAP);
        }
        taps++;
        stateTv.setText("TRIGGER #" + taps + " · ×" + n);
    }

    @Override
    public void onDestroy() {
        saveSetup();
        main.removeCallbacksAndMessages(null);
        for (Sensor s : sensors) {
            try { wm.removeView(s.view); } catch (Exception ignored) { }
        }
        for (View v : new View[]{target, bar}) {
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
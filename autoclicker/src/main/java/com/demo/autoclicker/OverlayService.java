package com.demo.autoclicker;

import android.annotation.SuppressLint;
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
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.util.Date;
import java.util.concurrent.CopyOnWriteArrayList;

public class OverlayService extends Service {

    private static final String PREFS = "setup";
    private static final long[] DELAYS = {0, 50, 100, 250};
    private static final int[] COUNTS = {1, 2, 3, 5, 10};
    private static final long TAP_GAP = 400;

    private static final long MIN_COOLDOWN_MS = 250;

    private static final int MAX_SENSORS = 8;
    private static final int MIN_SIZE = 24;
    private static final int MAX_SIZE = 300;
    private static final int DEFAULT_SIZE = 64;

    private static final int COLOR_TOLERANCE = 60;

    private static final int YELLOW = 0xFFFFD43B;
    private static final int RED = 0xFFFF4545;
    private static final int CYAN = 0xFF35D9FF;
    private static final int PANEL = 0xEE171B26;
    private static final int GREEN = 0xFF28C76F;
    private static final int GRAY = 0xFF8793A7;

    private static class Sensor {
        FrameLayout view;
        View border;
        TextView handle;
        WindowManager.LayoutParams lp;

        volatile int x, y;
        int width, height;

        volatile int[] base;
        volatile boolean lastHit;
        volatile long lastFireMs;
    }

    private WindowManager wm;

    private final CopyOnWriteArrayList<Sensor> sensors =
            new CopyOnWriteArrayList<>();

    private Sensor selectedSensor;

    private View target;
    private LinearLayout panel;
    private LinearLayout header;
    private TextView stateTv;
    private TextView selectedTv;
    private TextView minimizeBtn;

    private Button lockBtn;
    private Button delayBtn;
    private Button countBtn;
    private Button sensorSizeBtn;
    private Button targetSizeBtn;

    private WindowManager.LayoutParams tp, bp;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;

    private HandlerThread thread;
    private Handler bgHandler;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile int tapX, tapY;

    private volatile boolean locked;
    private volatile boolean needBase;
    private volatile boolean minimized;

    private int targetSize;
    private int delayIdx = 1;
    private int countIdx = 0;
    private int taps;

    private int captureW, captureH;
    private int screenW, screenH;

    private MediaProjection.Callback projectionCallback;

    // =====================================================
    // CRASH LOGGER
    // =====================================================

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashLogger();
    }

    private void installCrashLogger() {

        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();

        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {

            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));

                File dir = getExternalFilesDir(null);
                if (dir != null) {
                    File f = new File(dir, "crash.txt");
                    FileWriter fw = new FileWriter(f, true);
                    fw.write("=== " + new Date() + " ===\n");
                    fw.write(sw.toString());
                    fw.write("\n\n");
                    fw.close();
                }
            } catch (Throwable ignored) {}

            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // =====================================================
    // START COMMAND — Android 14 safe
    // =====================================================

    @SuppressLint("NewApi")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        try {
            NotificationManager nm = getSystemService(NotificationManager.class);

            nm.createNotificationChannel(
                    new NotificationChannel(
                            "sensor",
                            "Auto Clicker Sensor",
                            NotificationManager.IMPORTANCE_LOW
                    )
            );

            Notification notification =
                    new Notification.Builder(this, "sensor")
                            .setContentTitle("Auto Clicker Sensor")
                            .setContentText("Sensor monitoring is active")
                            .setSmallIcon(android.R.drawable.ic_menu_compass)
                            .build();

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                        1,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                );
            } else {
                startForeground(1, notification);
            }
        } catch (Throwable e) {
            logCrash("startForeground", e);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (projection != null) {
            return START_NOT_STICKY;
        }

        try {
            int code = intent.getIntExtra("code", 0);

            Intent data;
            if (Build.VERSION.SDK_INT >= 33) {
                data = intent.getParcelableExtra("data", Intent.class);
            } else {
                data = intent.getParcelableExtra("data");
            }

            if (data == null) {
                stopSelf();
                return START_NOT_STICKY;
            }

            MediaProjectionManager mpm =
                    getSystemService(MediaProjectionManager.class);

            projection = mpm.getMediaProjection(code, data);

            if (projection == null) {
                stopSelf();
                return START_NOT_STICKY;
            }

            wm = getSystemService(WindowManager.class);

            setupOverlay();
            setupCapture();

        } catch (Throwable e) {
            logCrash("onStartCommand", e);
            stopSelf();
        }

        return START_NOT_STICKY;
    }

    private void logCrash(String where, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));

            File dir = getExternalFilesDir(null);
            if (dir != null) {
                File f = new File(dir, "crash.txt");
                FileWriter fw = new FileWriter(f, true);
                fw.write("=== " + new Date() + " [" + where + "] ===\n");
                fw.write(sw.toString());
                fw.write("\n\n");
                fw.close();
            }
        } catch (Throwable ignored) {}
    }

    // =====================================================
    // OVERLAY SETUP
    // =====================================================

    private WindowManager.LayoutParams params(
            int width,
            int height,
            int x,
            int y
    ) {

        WindowManager.LayoutParams p =
                new WindowManager.LayoutParams(
                        width,
                        height,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                );

        p.gravity = Gravity.TOP | Gravity.START;
        p.x = x;
        p.y = y;
        p.alpha = 0.75f;

        return p;
    }

    private void setupOverlay() {

        DisplayMetrics dm = getResources().getDisplayMetrics();

        SharedPreferences prefs =
                getSharedPreferences(PREFS, MODE_PRIVATE);

        delayIdx = Math.min(
                prefs.getInt("delay", 1),
                DELAYS.length - 1
        );

        countIdx = Math.min(
                prefs.getInt("count", 0),
                COUNTS.length - 1
        );

        targetSize = prefs.getInt(
                "targetSize",
                dp(DEFAULT_SIZE)
        );

        int saved = prefs.getInt("n", 0);
        saved = Math.min(saved, MAX_SENSORS);

        if (saved > 0) {

            for (int i = 0; i < saved; i++) {

                int width = prefs.getInt(
                        "sw" + i,
                        dp(DEFAULT_SIZE)
                );

                int height = prefs.getInt(
                        "sh" + i,
                        dp(DEFAULT_SIZE)
                );

                int x = prefs.getInt(
                        "sx" + i,
                        dm.widthPixels / 2
                );

                int y = prefs.getInt(
                        "sy" + i,
                        dm.heightPixels / 4
                );

                addSensor(width, height, x, y);
            }

        } else {
            addSensor();
        }

        TextView tap = new TextView(this);

        tap.setText("TAP");
        tap.setTextColor(Color.WHITE);
        tap.setTextSize(13);
        tap.setTypeface(null, 1);
        tap.setGravity(Gravity.CENTER);
        tap.setBackground(targetBackground());

        target = tap;

        tp = params(
                targetSize,
                targetSize,
                dm.widthPixels - targetSize - dp(20),
                dm.heightPixels - targetSize - dp(140)
        );

        tp.x = prefs.getInt("tx", tp.x);
        tp.y = prefs.getInt("ty", tp.y);

        safeAddView(target, tp);

        makeDraggable(target, tp);

        createPanel();

        main.postDelayed(this::readPositions, 300);
    }

    private void safeAddView(View v, WindowManager.LayoutParams p) {
        try {
            wm.addView(v, p);
        } catch (Throwable e) {
            logCrash("addView", e);
            updateStatus("Overlay permission lost");
            stopSelf();
        }
    }

    private void safeUpdate(View v, WindowManager.LayoutParams p) {
        try {
            wm.updateViewLayout(v, p);
        } catch (Throwable e) {
            logCrash("updateViewLayout", e);
        }
    }

    private void safeRemove(View v) {
        if (v == null) return;
        try {
            wm.removeView(v);
        } catch (Throwable ignored) {}
    }

    // =====================================================
    // SENSOR CREATION
    // =====================================================

    private void addSensor() {

        DisplayMetrics dm = getResources().getDisplayMetrics();

        int i = sensors.size();

        int size = dp(DEFAULT_SIZE);

        addSensor(
                size,
                size,
                dm.widthPixels / 2 - size / 2
                        + (i % 3 - 1) * dp(75),
                dm.heightPixels / 4 + (i / 3) * dp(85)
        );
    }

    private void addSensor(
            int width,
            int height,
            int x,
            int y
    ) {

        if (sensors.size() >= MAX_SENSORS) {
            updateStatus("Maximum 8 sensors");
            return;
        }

        Sensor s = new Sensor();

        s.width = clamp(width, dp(MIN_SIZE), dp(MAX_SIZE));
        s.height = clamp(height, dp(MIN_SIZE), dp(MAX_SIZE));

        FrameLayout container = new FrameLayout(this);

        container.setClipChildren(false);
        container.setClipToPadding(false);

        View border = new View(this);
        border.setBackground(sensorBackground(YELLOW));

        FrameLayout.LayoutParams borderParams =
                new FrameLayout.LayoutParams(-1, -1);

        container.addView(border, borderParams);

        TextView handle = new TextView(this);

        handle.setText("◢");
        handle.setTextSize(15);
        handle.setTextColor(Color.BLACK);
        handle.setGravity(Gravity.CENTER);
        handle.setBackground(roundBg(YELLOW, dp(5)));

        FrameLayout.LayoutParams handleParams =
                new FrameLayout.LayoutParams(
                        dp(25),
                        dp(25),
                        Gravity.BOTTOM | Gravity.RIGHT
                );

        container.addView(handle, handleParams);

        s.view = container;
        s.border = border;
        s.handle = handle;

        s.lp = params(s.width, s.height, x, y);

        safeAddView(s.view, s.lp);

        sensors.add(s);

        makeSensorDraggable(s);
        makeSensorResizable(s);

        if (selectedSensor == null) {
            selectedSensor = s;
        }

        updateSensorAppearance(s);

        main.postDelayed(this::readPositions, 100);

        updatePanel();
    }

    private void removeSensor() {

        if (sensors.size() <= 1) {
            updateStatus("Keep at least one sensor");
            return;
        }

        Sensor s = selectedSensor;

        if (s == null) {
            s = sensors.get(sensors.size() - 1);
        }

        sensors.remove(s);

        safeRemove(s.view);

        selectedSensor = sensors.get(sensors.size() - 1);

        updatePanel();
        saveSetup();
    }

    // =====================================================
    // SENSOR SELECTION AND APPEARANCE
    // =====================================================

    private void selectSensor(Sensor selected) {

        selectedSensor = selected;

        for (Sensor s : sensors) {
            updateSensorAppearance(s);
        }

        updatePanel();
    }

    private void updateSensorAppearance(Sensor s) {

        if (s == null || s.border == null) return;

        int color;

        if (s.lastHit) {
            color = RED;
        } else if (s == selectedSensor && !locked) {
            color = CYAN;
        } else if (s.base == null && locked) {
            color = GRAY;
        } else {
            color = YELLOW;
        }

        s.border.setBackground(sensorBackground(color));

        s.handle.setVisibility(
                locked ? View.GONE : View.VISIBLE
        );
    }

    private GradientDrawable sensorBackground(int color) {

        GradientDrawable d = new GradientDrawable();

        d.setColor(Color.TRANSPARENT);
        d.setCornerRadius(dp(5));
        d.setStroke(dp(3), color);

        return d;
    }

    // =====================================================
    // SENSOR DRAGGING / RESIZING
    // =====================================================

    private void makeSensorDraggable(Sensor s) {

        s.view.setOnTouchListener(new View.OnTouchListener() {

            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {

                if (locked) return true;

                switch (e.getActionMasked()) {

                    case MotionEvent.ACTION_DOWN:

                        selectSensor(s);

                        downX = e.getRawX();
                        downY = e.getRawY();

                        startX = s.lp.x;
                        startY = s.lp.y;

                        moved = false;

                        return true;

                    case MotionEvent.ACTION_MOVE:

                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;

                        if (Math.abs(dx) + Math.abs(dy) > dp(4)) {
                            moved = true;
                        }

                        if (moved) {

                            s.lp.x = startX + Math.round(dx);
                            s.lp.y = startY + Math.round(dy);

                            safeUpdate(s.view, s.lp);

                            s.base = null;
                        }

                        return true;

                    case MotionEvent.ACTION_UP:

                        if (moved) {
                            saveSetup();
                            readPositions();
                        }

                        return true;
                }

                return true;
            }
        });
    }

    private void makeSensorResizable(Sensor s) {

        s.handle.setOnTouchListener(new View.OnTouchListener() {

            float downX, downY;

            int startWidth, startHeight;

            @Override
            public boolean onTouch(View v, MotionEvent e) {

                if (locked) return true;

                switch (e.getActionMasked()) {

                    case MotionEvent.ACTION_DOWN:

                        selectSensor(s);

                        downX = e.getRawX();
                        downY = e.getRawY();

                        startWidth = s.width;
                        startHeight = s.height;

                        return true;

                    case MotionEvent.ACTION_MOVE:

                        int dx = Math.round(e.getRawX() - downX);
                        int dy = Math.round(e.getRawY() - downY);

                        int newWidth = clamp(
                                startWidth + dx,
                                dp(MIN_SIZE),
                                dp(MAX_SIZE)
                        );

                        int newHeight = clamp(
                                startHeight + dy,
                                dp(MIN_SIZE),
                                dp(MAX_SIZE)
                        );

                        resizeSensor(s, newWidth, newHeight);

                        return true;

                    case MotionEvent.ACTION_UP:

                        saveSetup();
                        readPositions();

                        return true;
                }

                return true;
            }
        });
    }

    private void resizeSensor(
            Sensor s,
            int width,
            int height
    ) {

        s.width = width;
        s.height = height;

        s.lp.width = width;
        s.lp.height = height;

        safeUpdate(s.view, s.lp);

        s.base = null;

        updatePanel();
    }

    private void changeSensorSize(int amount) {

        if (locked || selectedSensor == null) return;

        Sensor s = selectedSensor;

        resizeSensor(
                s,
                s.width + dp(amount),
                s.height + dp(amount)
        );

        saveSetup();
    }

    // =====================================================
    // TAP SIZE
    // =====================================================

    private GradientDrawable targetBackground() {

        GradientDrawable d = new GradientDrawable();

        d.setShape(GradientDrawable.OVAL);
        d.setColor(0xCC28C76F);
        d.setStroke(dp(3), Color.WHITE);

        return d;
    }

    private void changeTargetSize(int amount) {

        if (locked) return;

        targetSize = clamp(
                targetSize + dp(amount),
                dp(MIN_SIZE),
                dp(MAX_SIZE)
        );

        tp.width = targetSize;
        tp.height = targetSize;

        safeUpdate(target, tp);

        readPositions();
        saveSetup();

        updatePanel();
    }

    // =====================================================
    // CONTROL PANEL UI
    // =====================================================

    private void createPanel() {

        panel = new LinearLayout(this);

        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(8));

        panel.setBackground(roundBg(PANEL, dp(14)));

        header = new LinearLayout(this);

        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);

        title.setText("  ◉  SENSOR CONTROL");
        title.setTextColor(Color.WHITE);
        title.setTextSize(13);
        title.setTypeface(null, 1);

        header.addView(
                title,
                new LinearLayout.LayoutParams(0, dp(38), 1)
        );

        // MINIMIZE BUTTON
        minimizeBtn = new TextView(this);

        minimizeBtn.setText("─");
        minimizeBtn.setTextColor(Color.WHITE);
        minimizeBtn.setTextSize(18);
        minimizeBtn.setGravity(Gravity.CENTER);

        header.addView(
                minimizeBtn,
                new LinearLayout.LayoutParams(dp(38), dp(38))
        );

        minimizeBtn.setOnClickListener(v -> toggleMinimize());

        // CLOSE BUTTON
        TextView close = new TextView(this);

        close.setText("✕");
        close.setTextColor(0xFFFF6565);
        close.setTextSize(18);
        close.setGravity(Gravity.CENTER);

        header.addView(
                close,
                new LinearLayout.LayoutParams(dp(38), dp(38))
        );

        close.setOnClickListener(v -> stopSelf());

        panel.addView(header);

        stateTv = new TextView(this);

        stateTv.setTextColor(GREEN);
        stateTv.setTextSize(12);
        stateTv.setPadding(dp(5), dp(4), dp(5), dp(4));

        panel.addView(stateTv);

        selectedTv = new TextView(this);

        selectedTv.setTextColor(0xFFB7C4D8);
        selectedTv.setTextSize(11);
        selectedTv.setPadding(dp(5), dp(3), dp(5), dp(6));

        panel.addView(selectedTv);

        LinearLayout row1 = newRow();

        lockBtn = addButton(row1, "LOCK", v -> toggleLock());

        addButton(row1, "＋ ADD", v -> {
            if (!locked) {
                addSensor();
                saveSetup();
            }
        });

        addButton(row1, "－ DEL", v -> {
            if (!locked) {
                removeSensor();
                saveSetup();
            }
        });

        panel.addView(row1);

        LinearLayout row2 = newRow();

        addButton(row2, "SENSOR −", v -> changeSensorSize(-8));

        sensorSizeBtn = addButton(
                row2,
                "64 × 64",
                v -> {
                    if (selectedSensor != null) {
                        updateStatus(
                                "Selected sensor size: "
                                        + dpToInt(selectedSensor.width)
                                        + " × "
                                        + dpToInt(selectedSensor.height)
                                        + " dp"
                        );
                    }
                }
        );

        addButton(row2, "SENSOR +", v -> changeSensorSize(8));

        panel.addView(row2);

        LinearLayout row3 = newRow();

        addButton(row3, "TAP SIZE −", v -> changeTargetSize(-8));

        targetSizeBtn = addButton(
                row3,
                "TAP SIZE",
                v -> updateStatus(
                        "TAP size: " + dpToInt(targetSize) + " dp"
                )
        );

        addButton(row3, "TAP SIZE +", v -> changeTargetSize(8));

        panel.addView(row3);

        LinearLayout row4 = newRow();

        delayBtn = addButton(
                row4,
                DELAYS[delayIdx] + "ms",
                v -> {
                    delayIdx = (delayIdx + 1) % DELAYS.length;
                    delayBtn.setText(DELAYS[delayIdx] + "ms");
                    saveSetup();
                }
        );

        countBtn = addButton(
                row4,
                "×" + COUNTS[countIdx],
                v -> {
                    countIdx = (countIdx + 1) % COUNTS.length;
                    countBtn.setText("×" + COUNTS[countIdx]);
                    saveSetup();
                }
        );

        panel.addView(row4);

        TextView footer = new TextView(this);

        footer.setText("Drag header to move • Tap ─ to minimize");
        footer.setTextColor(GRAY);
        footer.setTextSize(10);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(8), 0, dp(3));

        panel.addView(footer);

        bp = params(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                dp(10),
                dp(50)
        );

        bp.alpha = 1f;

        safeAddView(panel, bp);

        // ✅ Drag the HEADER, but move the PANEL
        makeDraggable(header, bp);

        updatePanel();
    }

    private void toggleMinimize() {

        minimized = !minimized;

        // Hide/show everything after header (index 0)
        for (int i = 1; i < panel.getChildCount(); i++) {
            panel.getChildAt(i).setVisibility(
                    minimized ? View.GONE : View.VISIBLE
            );
        }

        minimizeBtn.setText(minimized ? "＋" : "─");
    }

    private LinearLayout newRow() {

        LinearLayout row = new LinearLayout(this);

        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams rp =
                new LinearLayout.LayoutParams(-1, dp(43));

        rp.topMargin = dp(3);

        row.setLayoutParams(rp);

        return row;
    }

    private Button addButton(
            LinearLayout row,
            String label,
            View.OnClickListener listener
    ) {

        Button b = new Button(this);

        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(10);
        b.setAllCaps(false);

        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);

        b.setPadding(dp(3), 0, dp(3), 0);

        b.setBackground(roundBg(0xFF30394B, dp(8)));

        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, dp(38), 1);

        lp.setMargins(dp(2), 0, dp(2), 0);

        row.addView(b, lp);

        b.setOnClickListener(listener);

        return b;
    }

    private void updatePanel() {
        try {
            if (panel == null || stateTv == null) return;

            stateTv.setText(
                    locked
                            ? "● MONITORING ACTIVE"
                            : "● EDIT MODE"
            );

            stateTv.setTextColor(locked ? GREEN : YELLOW);

            if (selectedSensor != null && selectedTv != null) {

                selectedTv.setText(
                        "Selected sensor  |  "
                                + (sensors.indexOf(selectedSensor) + 1)
                                + " / "
                                + sensors.size()
                                + "     "
                                + dpToInt(selectedSensor.width)
                                + " × "
                                + dpToInt(selectedSensor.height)
                                + " dp"
                );

                if (sensorSizeBtn != null) {
                    sensorSizeBtn.setText(
                            dpToInt(selectedSensor.width)
                                    + " × "
                                    + dpToInt(selectedSensor.height)
                    );
                }
            } else if (selectedTv != null) {
                selectedTv.setText("No sensor selected");
            }

            if (targetSizeBtn != null) {
                targetSizeBtn.setText("TAP " + dpToInt(targetSize) + "dp");
            }

            if (lockBtn != null) {
                lockBtn.setText(locked ? "EDIT" : "LOCK");
            }

            if (delayBtn != null) {
                delayBtn.setText(DELAYS[delayIdx] + "ms");
            }

            if (countBtn != null) {
                countBtn.setText("×" + COUNTS[countIdx]);
            }
        } catch (Throwable e) {
            logCrash("updatePanel", e);
        }
    }

    private void updateStatus(String message) {

        if (stateTv != null) {
            stateTv.setText(message);
        }
    }

    // =====================================================
    // DRAGGABLE OVERLAYS
    // =====================================================

    private void makeDraggable(
            final View view,
            final WindowManager.LayoutParams p
    ) {

        view.setOnTouchListener(new View.OnTouchListener() {

            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {

                switch (e.getActionMasked()) {

                    case MotionEvent.ACTION_DOWN:

                        downX = e.getRawX();
                        downY = e.getRawY();

                        startX = p.x;
                        startY = p.y;

                        moved = false;

                        return true;

                    case MotionEvent.ACTION_MOVE:

                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;

                        if (Math.abs(dx) + Math.abs(dy) > dp(4)) {
                            moved = true;
                        }

                        if (moved) {

                            p.x = startX + Math.round(dx);
                            p.y = startY + Math.round(dy);

                            // ✅ If dragging header, move the PANEL (window view),
                            //    not the header (which is a child of panel).
                            if (view == header && panel != null) {
                                safeUpdate(panel, p);
                            } else {
                                safeUpdate(view, p);
                            }
                        }

                        return true;

                    case MotionEvent.ACTION_UP:

                        if (moved) {
                            saveSetup();
                            readPositions();
                        }

                        return true;
                }

                return true;
            }
        });
    }

    // =====================================================
    // LOCK / UNLOCK
    // =====================================================

    private void toggleLock() {

        locked = !locked;

        int flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;

        for (Sensor s : sensors) {

            if (locked) {
                s.lp.flags |= flag;
            } else {
                s.lp.flags &= ~flag;
            }

            safeUpdate(s.view, s.lp);

            s.base = null;
            s.lastHit = false;
            s.lastFireMs = 0;

            updateSensorAppearance(s);
        }

        if (locked) {
            tp.flags |= flag;
        } else {
            tp.flags &= ~flag;
        }

        safeUpdate(target, tp);

        needBase = locked;

        readPositions();

        updatePanel();
        saveSetup();
    }

    // =====================================================
    // SAVE / RESTORE
    // =====================================================

    private void saveSetup() {

        if (wm == null || tp == null) return;

        SharedPreferences.Editor e =
                getSharedPreferences(PREFS, MODE_PRIVATE).edit();

        e.putInt("n", sensors.size());

        for (int i = 0; i < sensors.size(); i++) {

            Sensor s = sensors.get(i);

            e.putInt("sx" + i, s.lp.x);
            e.putInt("sy" + i, s.lp.y);

            e.putInt("sw" + i, s.width);
            e.putInt("sh" + i, s.height);
        }

        e.putInt("tx", tp.x);
        e.putInt("ty", tp.y);

        e.putInt("targetSize", targetSize);

        e.putInt("delay", delayIdx);
        e.putInt("count", countIdx);

        e.apply();
    }

    // =====================================================
    // SCREEN CAPTURE — Android 14 safe
    // =====================================================

    @SuppressLint("NewApi")
    private void setupCapture() {

        DisplayMetrics dm = new DisplayMetrics();

        try {
            DisplayManager displayManager = getSystemService(DisplayManager.class);
            Display systemDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY);

            if (systemDisplay == null) {
                logCrash("setupCapture", new RuntimeException("Display is null"));
                stopSelf();
                return;
            }

            systemDisplay.getRealMetrics(dm);

        } catch (Throwable e) {
            logCrash("getRealMetrics", e);
            stopSelf();
            return;
        }

        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        if (screenW <= 0 || screenH <= 0) {
            stopSelf();
            return;
        }

        captureW = Math.max(1, screenW / 2);
        captureH = Math.max(1, screenH / 2);

        try {
            thread = new HandlerThread("capture");
            thread.start();
            bgHandler = new Handler(thread.getLooper());
        } catch (Throwable e) {
            logCrash("HandlerThread", e);
            stopSelf();
            return;
        }

        projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(OverlayService.this::stopSelf);
            }
        };

        try {
            projection.registerCallback(projectionCallback, main);
        } catch (Throwable e) {
            logCrash("registerCallback", e);
        }

        try {
            reader = ImageReader.newInstance(
                    captureW,
                    captureH,
                    PixelFormat.RGBA_8888,
                    3
            );
        } catch (Throwable e) {
            logCrash("ImageReader.newInstance", e);
            stopSelf();
            return;
        }

        reader.setOnImageAvailableListener(
                r -> {
                    Image img = null;
                    try {
                        img = r.acquireLatestImage();
                        if (img != null) {
                            analyze(img, captureW, captureH);
                        }
                    } catch (Throwable e) {
                        logCrash("analyze", e);
                    } finally {
                        if (img != null) {
                            try { img.close(); } catch (Throwable ignored) {}
                        }
                    }
                },
                bgHandler
        );

        try {
            display = projection.createVirtualDisplay(
                    "sensor",
                    captureW,
                    captureH,
                    dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(),
                    null,
                    bgHandler
            );
        } catch (Throwable e) {
            logCrash("createVirtualDisplay", e);
            stopSelf();
        }
    }

    // =====================================================
    // POSITION READING
    // =====================================================

    private void readPositions() {

        for (Sensor s : sensors) {
            s.x = s.lp.x;
            s.y = s.lp.y;
        }

        if (tp != null) {
            tapX = tp.x + tp.width / 2;
            tapY = tp.y + tp.height / 2;
        }
    }

    // =====================================================
    // SCREEN DETECTION
    // =====================================================

    private void analyze(Image img, int w, int h) {

        if (!locked) return;

        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();

        int ps = plane.getPixelStride();
        int rs = plane.getRowStride();

        float scaleX = (float) w / screenW;
        float scaleY = (float) h / screenH;

        if (needBase) {
            for (Sensor s : sensors) {
                s.base = average(buf, ps, rs, s, w, h, scaleX, scaleY);
                s.lastHit = false;

                final Sensor sensor = s;
                main.post(() -> updateSensorAppearance(sensor));
            }

            needBase = false;
            return;
        }

        long now = System.currentTimeMillis();

        for (Sensor s : sensors) {

            final int[] base = s.base;
            if (base == null) continue;

            boolean hit = covered(buf, ps, rs, s, base, w, h, scaleX, scaleY);

            if (hit && !s.lastHit) {

                s.lastHit = true;

                final Sensor sensor = s;
                main.post(() -> updateSensorAppearance(sensor));

                if (now - s.lastFireMs > MIN_COOLDOWN_MS) {
                    s.lastFireMs = now;
                    main.postDelayed(this::fireTap, DELAYS[delayIdx]);
                }

            } else if (!hit && s.lastHit) {

                s.lastHit = false;

                final Sensor sensor = s;
                main.post(() -> updateSensorAppearance(sensor));
            }
        }
    }

    // =====================================================
    // BASE COLOR
    // =====================================================

    private int[] average(
            ByteBuffer buf,
            int ps,
            int rs,
            Sensor s,
            int w,
            int h,
            float scaleX,
            float scaleY
    ) {

        int sx = Math.round(s.x * scaleX);
        int sy = Math.round(s.y * scaleY);
        int sw = Math.max(1, Math.round(s.width * scaleX));
        int sh = Math.max(1, Math.round(s.height * scaleY));

        int inset = Math.min(sw, sh) / 5;

        int x0 = Math.max(0, sx + inset);
        int y0 = Math.max(0, sy + inset);

        int x1 = Math.min(w - 1, sx + sw - inset);
        int y1 = Math.min(h - 1, sy + sh - inset);

        if (x1 <= x0 || y1 <= y0) return null;

        long red = 0, green = 0, blue = 0;
        int n = 0;

        for (int y = y0; y < y1; y += 3) {

            for (int x = x0; x < x1; x += 3) {

                int i = y * rs + x * ps;

                if (i < 0 || i + 2 >= buf.limit()) continue;

                red += buf.get(i) & 255;
                green += buf.get(i + 1) & 255;
                blue += buf.get(i + 2) & 255;

                n++;
            }
        }

        if (n == 0) return null;

        return new int[]{
                (int) (red / n),
                (int) (green / n),
                (int) (blue / n)
        };
    }

    // =====================================================
    // OBJECT DETECTION
    // =====================================================

    private boolean covered(
            ByteBuffer buf,
            int ps,
            int rs,
            Sensor s,
            int[] base,
            int w,
            int h,
            float scaleX,
            float scaleY
    ) {

        if (base == null) return false;

        int sx = Math.round(s.x * scaleX);
        int sy = Math.round(s.y * scaleY);
        int sw = Math.max(1, Math.round(s.width * scaleX));
        int sh = Math.max(1, Math.round(s.height * scaleY));

        int inset = Math.min(sw, sh) / 5;

        int x0 = Math.max(0, sx + inset);
        int y0 = Math.max(0, sy + inset);

        int x1 = Math.min(w - 1, sx + sw - inset);
        int y1 = Math.min(h - 1, sy + sh - inset);

        if (x1 <= x0 || y1 <= y0) return false;

        int n = 0;
        int diff = 0;

        for (int y = y0; y < y1; y += 3) {

            for (int x = x0; x < x1; x += 3) {

                int i = y * rs + x * ps;

                if (i < 0 || i + 2 >= buf.limit()) continue;

                int d =
                        Math.abs((buf.get(i) & 255) - base[0])
                        + Math.abs((buf.get(i + 1) & 255) - base[1])
                        + Math.abs((buf.get(i + 2) & 255) - base[2]);

                if (d > COLOR_TOLERANCE) {
                    diff++;
                }

                n++;
            }
        }

        return n > 0 && diff > n / 4;
    }

    // =====================================================
    // TAP ACTION
    // =====================================================

    private void fireTap() {

        if (!locked) return;

        final ClickService cs = ClickService.instance;

        if (cs == null || !cs.isConnected()) {
            updateStatus("Enable Accessibility Service");
            return;
        }

        final int tx = tapX;
        final int ty = tapY;
        final int n = COUNTS[countIdx];

        for (int i = 0; i < n; i++) {

            main.postDelayed(() -> {
                try {
                    cs.tap(tx, ty);
                } catch (Throwable e) {
                    logCrash("cs.tap", e);
                }
            }, i * TAP_GAP);
        }

        taps++;

        updateStatus("TRIGGER #" + taps + "  |  ×" + n);
    }

    // =====================================================
    // HELPERS
    // =====================================================

    private GradientDrawable roundBg(int color, int radius) {

        GradientDrawable d = new GradientDrawable();

        d.setColor(color);
        d.setCornerRadius(radius);

        return d;
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return Math.round(
                value * getResources().getDisplayMetrics().density
        );
    }

    private int dpToInt(int pixels) {
        return Math.round(
                pixels / getResources().getDisplayMetrics().density
        );
    }

    // =====================================================
    // SERVICE DESTROY
    // =====================================================

    @Override
    public void onDestroy() {

        saveSetup();

        main.removeCallbacksAndMessages(null);

        if (projection != null && projectionCallback != null) {
            try {
                projection.unregisterCallback(projectionCallback);
            } catch (Throwable ignored) {}
        }

        for (Sensor s : sensors) {
            safeRemove(s.view);
        }

        safeRemove(target);
        safeRemove(panel);

        if (display != null) {
            try { display.release(); } catch (Throwable ignored) {}
            display = null;
        }

        if (reader != null) {
            try { reader.close(); } catch (Throwable ignored) {}
            reader = null;
        }

        if (projection != null) {
            try { projection.stop(); } catch (Throwable ignored) {}
            projection = null;
        }

        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }

        super.onDestroy();
    }
}
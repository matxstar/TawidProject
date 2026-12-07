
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.concurrent.CopyOnWriteArrayList;

public class OverlayService extends Service {

    private static final String PREFS = "setup";
    private static final long[] DELAYS = {0, 50, 100, 250};
    private static final int[] COUNTS = {1, 2, 3, 5, 10};
    private static final long TAP_GAP = 400;

    private static final int MAX_SENSORS = 8;
    private static final int MIN_SIZE = 24;
    private static final int MAX_SIZE = 300;
    private static final int DEFAULT_SIZE = 64;

    private static final int YELLOW = 0xFFFFD43B;
    private static final int RED = 0xFFFF4545;
    private static final int CYAN = 0xFF35D9FF;
    private static final int PANEL = 0xEE171B26;
    private static final int GREEN = 0xFF28C76F;

    private static class Sensor {
        FrameLayout view;
        View border;
        TextView handle;
        WindowManager.LayoutParams lp;

        volatile int x, y;
        int width, height;

        int[] base;
        boolean lastHit;
    }

    private WindowManager wm;

    private final CopyOnWriteArrayList<Sensor> sensors =
            new CopyOnWriteArrayList<>();

    private Sensor selectedSensor;

    private View target;
    private LinearLayout panel;
    private TextView stateTv;
    private TextView selectedTv;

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
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile int tapX, tapY;

    private volatile boolean locked;
    private volatile boolean needBase;

    private boolean seen;

    private int targetSize;
    private int delayIdx = 1;
    private int countIdx = 0;
    private int taps;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        if (projection != null || intent == null) {
            return START_NOT_STICKY;
        }

        NotificationManager nm =
                getSystemService(NotificationManager.class);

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

        int code = intent.getIntExtra("code", 0);

        Intent data;
        if (Build.VERSION.SDK_INT >= 33) {
            data = intent.getParcelableExtra("data", Intent.class);
        } else {
            data = intent.getParcelableExtra("data");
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

        return START_NOT_STICKY;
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

        // TAP TARGET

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

        wm.addView(target, tp);

        makeDraggable(target, tp);

        // CONTROL PANEL

        createPanel();

        main.postDelayed(this::readPositions, 300);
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
                new FrameLayout.LayoutParams(
                        -1,
                        -1
                );

        container.addView(border, borderParams);

        // RESIZE HANDLE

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

        s.lp = params(
                s.width,
                s.height,
                x,
                y
        );

        wm.addView(s.view, s.lp);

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

        try {
            wm.removeView(s.view);
        } catch (Exception ignored) {
        }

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
    // SENSOR DRAGGING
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

                            wm.updateViewLayout(s.view, s.lp);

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

    // =====================================================
    // SENSOR RESIZING
    // =====================================================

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

        wm.updateViewLayout(s.view, s.lp);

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

        wm.updateViewLayout(target, tp);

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

        // HEADER

        LinearLayout header = new LinearLayout(this);

        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);

        title.setText("  ◉  SENSOR CONTROL");
        title.setTextColor(Color.WHITE);
        title.setTextSize(13);
        title.setTypeface(null, 1);

        header.addView(
                title,
                new LinearLayout.LayoutParams(
                        0,
                        dp(38),
                        1
                )
        );

        TextView close = new TextView(this);

        close.setText("✕");
        close.setTextColor(0xFFFF6565);
        close.setTextSize(18);
        close.setGravity(Gravity.CENTER);

        header.addView(
                close,
                new LinearLayout.LayoutParams(
                        dp(38),
                        dp(38)
                )
        );

        close.setOnClickListener(v -> stopSelf());

        panel.addView(header);

        // STATUS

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

        // ROW 1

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

        // ROW 2 - SENSOR SIZE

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

        // ROW 3 - TARGET SIZE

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

        // ROW 4 - DELAY AND COUNT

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

        // FOOTER

        TextView footer = new TextView(this);

        footer.setText("Drag sensor to move • Drag corner to resize");
        footer.setTextColor(0xFF8793A7);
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

        wm.addView(panel, bp);

        makeDraggable(panel, bp);

        updatePanel();
    }

    private LinearLayout newRow() {

        LinearLayout row = new LinearLayout(this);

        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams rp =
                new LinearLayout.LayoutParams(
                        -1,
                        dp(43)
                );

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
                new LinearLayout.LayoutParams(
                        0,
                        dp(38),
                        1
                );

        lp.setMargins(dp(2), 0, dp(2), 0);

        row.addView(b, lp);

        b.setOnClickListener(listener);

        return b;
    }

    private void updatePanel() {

        if (stateTv == null) return;

        stateTv.setText(
                locked
                        ? "● MONITORING ACTIVE"
                        : "● EDIT MODE"
        );

        stateTv.setTextColor(
                locked ? GREEN : YELLOW
        );

        if (selectedSensor != null) {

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

            sensorSizeBtn.setText(
                    dpToInt(selectedSensor.width)
                            + " × "
                            + dpToInt(selectedSensor.height)
            );
        }

        targetSizeBtn.setText(
                "TAP " + dpToInt(targetSize) + "dp"
        );

        lockBtn.setText(locked ? "EDIT" : "LOCK");
        delayBtn.setText(DELAYS[delayIdx] + "ms");
        countBtn.setText("×" + COUNTS[countIdx]);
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
            View view,
            WindowManager.LayoutParams p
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

                            wm.updateViewLayout(view, p);

                            if (view == target) {
                                readPositions();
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

            wm.updateViewLayout(s.view, s.lp);

            updateSensorAppearance(s);

            if (locked) {
                s.base = null;
                s.lastHit = false;
            }
        }

        if (locked) {
            tp.flags |= flag;
        } else {
            tp.flags &= ~flag;
        }

        wm.updateViewLayout(target, tp);

        seen = false;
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
    // SCREEN CAPTURE
    // =====================================================

    private void setupCapture() {

        DisplayMetrics dm = new DisplayMetrics();

        wm.getDefaultDisplay().getRealMetrics(dm);

        int w = dm.widthPixels;
        int h = dm.heightPixels;

        thread = new HandlerThread("capture");

        thread.start();

        Handler bg = new Handler(thread.getLooper());

        projection.registerCallback(
                new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        main.post(OverlayService.this::stopSelf);
                    }
                },
                main
        );

        reader = ImageReader.newInstance(
                w,
                h,
                PixelFormat.RGBA_8888,
                2
        );

        reader.setOnImageAvailableListener(
                r -> {

                    Image img = r.acquireLatestImage();

                    if (img == null) return;

                    try {
                        analyze(img, w, h);
                    } finally {
                        img.close();
                    }
                },
                bg
        );

        display = projection.createVirtualDisplay(
                "sensor",
                w,
                h,
                dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(),
                null,
                bg
        );
    }

    // =====================================================
    // SCREEN DETECTION
    // =====================================================

    private void readPositions() {

        int[] location = new int[2];

        for (Sensor s : sensors) {

            s.view.getLocationOnScreen(location);

            s.x = location[0];
            s.y = location[1];
        }

        if (target != null) {

            target.getLocationOnScreen(location);

            tapX = location[0] + targetSize / 2;
            tapY = location[1] + targetSize / 2;
        }
    }

    private void analyze(Image img, int w, int h) {

        if (!locked) return;

        Image.Plane plane = img.getPlanes()[0];

        ByteBuffer buf = plane.getBuffer();

        int ps = plane.getPixelStride();
        int rs = plane.getRowStride();

        if (needBase) {

            for (Sensor s : sensors) {

                s.base = average(
                        buf,
                        ps,
                        rs,
                        s,
                        w,
                        h
                );

                s.lastHit = false;

                final Sensor sensor = s;

                main.post(() -> updateSensorAppearance(sensor));
            }

            needBase = false;
            seen = false;

            return;
        }

        boolean anyHit = false;

        for (Sensor s : sensors) {

            if (s.base == null) continue;

            boolean hit = covered(
                    buf,
                    ps,
                    rs,
                    s,
                    w,
                    h
            );

            if (hit) {
                anyHit = true;
            }

            if (hit != s.lastHit) {

                s.lastHit = hit;

                final Sensor sensor = s;

                main.post(() -> updateSensorAppearance(sensor));
            }
        }

        if (anyHit) {

            seen = true;

        } else if (seen) {

            seen = false;

            long delay = DELAYS[delayIdx];

            main.postDelayed(
                    this::fireTap,
                    delay
            );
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
            int h
    ) {

        int inset = Math.min(
                s.width,
                s.height
        ) / 5;

        int x0 = Math.max(0, s.x + inset);
        int y0 = Math.max(0, s.y + inset);

        int x1 = Math.min(
                w - 1,
                s.x + s.width - inset
        );

        int y1 = Math.min(
                h - 1,
                s.y + s.height - inset
        );

        if (x1 <= x0 || y1 <= y0) return null;

        long red = 0;
        long green = 0;
        long blue = 0;

        int n = 0;

        for (int y = y0; y < y1; y += 3) {

            for (int x = x0; x < x1; x += 3) {

                int i = y * rs + x * ps;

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
            int w,
            int h
    ) {

        if (s.base == null) return false;

        int inset = Math.min(
                s.width,
                s.height
        ) / 5;

        int x0 = Math.max(0, s.x + inset);
        int y0 = Math.max(0, s.y + inset);

        int x1 = Math.min(
                w - 1,
                s.x + s.width - inset
        );

        int y1 = Math.min(
                h - 1,
                s.y + s.height - inset
        );

        if (x1 <= x0 || y1 <= y0) return false;

        int n = 0;
        int diff = 0;

        for (int y = y0; y < y1; y += 3) {

            for (int x = x0; x < x1; x += 3) {

                int i = y * rs + x * ps;

                int d =
                        Math.abs((buf.get(i) & 255) - s.base[0])
                        + Math.abs((buf.get(i + 1) & 255) - s.base[1])
                        + Math.abs((buf.get(i + 2) & 255) - s.base[2]);

                if (d > 60) {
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

        if (cs == null) {

            updateStatus("Enable Accessibility Service");

            return;
        }

        final int n = COUNTS[countIdx];

        for (int i = 0; i < n; i++) {

            main.postDelayed(
                    () -> cs.tap(tapX, tapY),
                    i * TAP_GAP
            );
        }

        taps++;

        updateStatus(
                "TRIGGER #" + taps + "  |  ×" + n
        );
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

        if (wm != null) {

            for (Sensor s : sensors) {

                try {
                    wm.removeView(s.view);
                } catch (Exception ignored) {
                }
            }

            if (target != null) {

                try {
                    wm.removeView(target);
                } catch (Exception ignored) {
                }
            }

            if (panel != null) {

                try {
                    wm.removeView(panel);
                } catch (Exception ignored) {
                }
            }
        }

        if (display != null) {
            display.release();
        }

        if (reader != null) {
            reader.close();
        }

        if (projection != null) {
            projection.stop();
        }

        if (thread != null) {
            thread.quitSafely();
        }

        super.onDestroy();
    }
}

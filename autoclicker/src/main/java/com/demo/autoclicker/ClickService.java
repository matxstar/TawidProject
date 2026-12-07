package com.demo.autoclicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/** Performs the actual tap. Must be switched on in Settings > Accessibility. */
public class ClickService extends AccessibilityService {

    static volatile ClickService instance;

    private volatile boolean connected;

    public boolean isConnected() {
        return connected && instance == this;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        connected = true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        instance = null;
        super.onDestroy();
    }

    /** Taps the screen at (x, y) in screen pixels. */
    void tap(float x, float y) {
        if (!connected || instance != this) return;

        try {
            Path p = new Path();
            p.moveTo(x, y);

            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(
                            new GestureDescription.StrokeDescription(p, 0, 40)
                    )
                    .build();

            dispatchGesture(g, null, null);

        } catch (Throwable ignored) {
            // never crash the caller — queue / state may be invalid
        }
    }
}
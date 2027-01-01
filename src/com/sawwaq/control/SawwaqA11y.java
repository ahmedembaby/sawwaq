package com.sawwaq.control;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/** The hands. Without this service the agent can only look, not touch. */
public class SawwaqA11y extends AccessibilityService {

    private static volatile SawwaqA11y instance;

    public static SawwaqA11y get() {
        return instance;
    }

    public static boolean ready() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.add(Log.Kind.INFO, "خدمة الوصول اتوصلت", "");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // The loop polls the tree when it needs it; no per-event work here.
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        Log.add(Log.Kind.WARN, "خدمة الوصول اتقفلت", "");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }
}

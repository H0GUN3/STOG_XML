package com.stog.app;

import android.app.Dialog;
import android.view.View;
import android.view.Window;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

public final class AppWindowBars {
    private AppWindowBars() { }

    static void install(Window window) {
        View decor = window.getDecorView();
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(window, decor);
        bars.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsetsCompat.Type.navigationBars());
        decor.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused) bars.hide(WindowInsetsCompat.Type.navigationBars());
        });
    }

    public static void show(Dialog dialog) {
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) install(window);
    }
}

package com.fomodj.bc1battery;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ConnectPopup {
    private final Context context;
    private final Handler handler;
    private final WindowManager windows;
    private final Runnable dismiss = this::remove;
    private LinearLayout active;

    ConnectPopup(Context context, Handler handler) {
        this.context = context;
        this.handler = handler;
        windows = context.getSystemService(WindowManager.class);
    }

    boolean show(String device, BatteryProtocol.Levels levels) {
        PowerManager power = context.getSystemService(PowerManager.class);
        if (windows == null || !Settings.canDrawOverlays(context) || (power != null && !power.isInteractive())) {
            return false;
        }
        remove();
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(17), dp(20), dp(11));
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(0xff1d2d2c);
        surface.setCornerRadius(dp(22));
        surface.setStroke(dp(1), 0xff36514a);
        panel.setBackground(surface);
        panel.setElevation(dp(8));

        TextView heading = text(device + " 已连接", 19, 0xfff0f8f3);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        panel.addView(heading);
        TextView battery = text(levels.text(), 24, 0xff98ebc2);
        battery.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        battery.setPadding(0, dp(12), 0, dp(4));
        panel.addView(battery);
        Button close = new Button(context);
        close.setText("关闭");
        close.setOnClickListener(v -> remove());
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(-2, -2);
        closeParams.gravity = Gravity.END;
        panel.addView(close, closeParams);

        int width = Math.min(dp(370), context.getResources().getDisplayMetrics().widthPixels - dp(36));
        if (width <= 0) return false;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.y = dp(20);
        params.setTitle("BC1 电量连接提示");
        try {
            windows.addView(panel, params);
            active = panel;
            handler.postDelayed(dismiss, 6_000);
            return true;
        } catch (SecurityException | WindowManager.BadTokenException | IllegalArgumentException error) {
            return false;
        }
    }

    void remove() {
        handler.removeCallbacks(dismiss);
        LinearLayout panel = active;
        active = null;
        if (panel != null) {
            try { windows.removeViewImmediate(panel); } catch (IllegalArgumentException detached) {}
        }
    }

    private TextView text(String text, float size, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

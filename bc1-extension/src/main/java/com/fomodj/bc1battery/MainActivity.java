package com.fomodj.bc1battery;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@SuppressLint("MissingPermission")
public final class MainActivity extends Activity {
    private static final int BLUETOOTH_REQUEST = 10;
    private static final int NOTIFICATIONS_REQUEST = 11;
    private static final int BG = 0xff111718;
    private static final int PANEL = 0xff202c2c;
    private static final int INK = 0xfff0f8f3;
    private static final int SUB = 0xffbad0c6;
    private static final int MINT = 0xff91e5bd;
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private TextView left;
    private TextView right;
    private TextView status;
    private TextView island;
    private TextView deviceName;
    private Spinner devicePicker;
    private Button start;
    private Button stop;
    private Button notifications;
    private Button popupPermission;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        scroller.setBackgroundColor(BG);
        LinearLayout box = stack();
        box.setPadding(dp(24), dp(28), dp(24), dp(20));
        scroller.addView(box);
        setContentView(scroller);

        box.addView(text("BC1 电量扩展", 29, INK, true));
        deviceName = text("Baseus BC1", 15, SUB, false);
        box.addView(deviceName, spaced(6));

        LinearLayout readings = new LinearLayout(this);
        readings.setPadding(dp(14), dp(18), dp(14), dp(18));
        readings.setBackground(round(PANEL, 24));

        LinearLayout leftPanel = stack();
        LinearLayout rightPanel = stack();
        leftPanel.setGravity(Gravity.CENTER_HORIZONTAL);
        rightPanel.setGravity(Gravity.CENTER_HORIZONTAL);
        left = text("—", 42, MINT, true);
        right = text("—", 42, MINT, true);
        leftPanel.addView(text("左耳", 16, SUB, false));
        leftPanel.addView(left);
        rightPanel.addView(text("右耳", 16, SUB, false));
        rightPanel.addView(right);
        readings.addView(leftPanel, new LinearLayout.LayoutParams(0, -2, 1));
        readings.addView(rightPanel, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(readings, spaced(20));

        status = text("", 15, INK, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(status, spaced(16));

        devicePicker = new Spinner(this);
        devicePicker.setContentDescription("已配对的 BC1 耳机");
        box.addView(devicePicker, spaced(12));

        start = button("开始监听");
        start.setBackgroundTintList(ColorStateList.valueOf(MINT));
        start.setTextColor(BG);
        box.addView(start, spaced(8));
        start.setOnClickListener(v -> begin());

        stop = button("停止监听");
        box.addView(stop, spaced(4));
        stop.setOnClickListener(v -> stopService(new Intent(this, BatteryService.class)));

        notifications = button("允许通知");
        box.addView(notifications, spaced(12));
        notifications.setOnClickListener(v -> notificationSettings());

        popupPermission = button("允许连接弹窗");
        box.addView(popupPermission, spaced(4));
        popupPermission.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));

        island = text("", 14, SUB, false);
        box.addView(island, spaced(12));
    }

    @Override public void onResume() {
        super.onResume();
        BatteryService.listener = this::render;
        loadDevices();
        render(BatteryService.state);
    }

    @Override public void onPause() {
        BatteryService.listener = null;
        super.onPause();
    }

    private void begin() {
        if (!BatteryService.bluetoothAllowed(this)) {
            if (Build.VERSION.SDK_INT >= 31) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BLUETOOTH_REQUEST);
            return;
        }
        int selection = devicePicker.getSelectedItemPosition();
        if (selection < 0 || selection >= devices.size()) {
            status.setText("请在系统蓝牙设置中将 BC1 配对，再回到这里。");
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            return;
        }
        BluetoothDevice device = devices.get(selection);
        String address = device.getAddress();
        getPreferences(MODE_PRIVATE).edit().putString("selected", address).apply();
        try {
            startForegroundService(new Intent(this, BatteryService.class).putExtra(BatteryService.EXTRA_ADDRESS, address));
            status.setText("正在启动监听");
        } catch (IllegalStateException | SecurityException unavailable) {
            status.setText("系统未允许启动监听。请确认附近设备权限。");
        }
    }

    private void loadDevices() {
        devices.clear();
        if (BatteryService.bluetoothAllowed(this)) {
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter != null) {
                for (BluetoothDevice device : adapter.getBondedDevices()) {
                    String name = device.getName();
                    if (name != null && name.toUpperCase(Locale.ROOT).contains("BC1")) devices.add(device);
                }
                devices.sort(Comparator.comparing(BluetoothDevice::getName));
            }
        }
        List<String> names = new ArrayList<>();
        String selected = getPreferences(MODE_PRIVATE).getString("selected", "");
        int selection = 0;
        for (BluetoothDevice device : devices) {
            if (device.getAddress().equals(selected)) selection = names.size();
            names.add(device.getName());
        }
        if (names.isEmpty()) names.add("没有读到已配对的 BC1");
        ArrayAdapter<String> list = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        list.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        devicePicker.setAdapter(list);
        devicePicker.setSelection(selection);
    }

    private void render(BatteryService.State state) {
        deviceName.setText(state.device());
        status.setText(state.message());
        BatteryProtocol.Levels levels = state.levels();
        left.setText(levels == null ? "—" : BatteryProtocol.Levels.format(levels.left()));
        right.setText(levels == null ? "—" : BatteryProtocol.Levels.format(levels.right()));
        island.setText("超级岛 · " + state.island());
        start.setText(state.running() ? "立即读取" : "开始监听");
        stop.setVisibility(state.running() ? View.VISIBLE : View.GONE);
        NotificationManager manager = getSystemService(NotificationManager.class);
        notifications.setText(manager.areNotificationsEnabled() ? "通知设置" : "允许通知");
        popupPermission.setText(Settings.canDrawOverlays(this) ? "连接弹窗已允许" : "允许连接弹窗");
    }

    private void notificationSettings() {
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS_REQUEST);
        } else {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == BLUETOOTH_REQUEST) {
            loadDevices();
            if (BatteryService.bluetoothAllowed(this) && !devices.isEmpty()) begin();
            else status.setText("需要附近设备权限，并在系统里配对 BC1。");
        } else if (request == NOTIFICATIONS_REQUEST) {
            render(BatteryService.state);
        }
    }

    private LinearLayout stack() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String title) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        return button;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

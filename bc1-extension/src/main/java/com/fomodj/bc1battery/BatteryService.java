package com.fomodj.bc1battery;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@SuppressLint("MissingPermission")
public final class BatteryService extends Service {
    static final String EXTRA_ADDRESS = "address";
    static final String ACTION_STOP = "com.fomodj.bc1battery.STOP";
    private static final String STATUS_CHANNEL = "bc1_levels";
    private static final String CONNECT_CHANNEL = "bc1_connection";
    private static final int MONITOR_ID = 801;
    private static final int CONNECT_ID = 802;
    private static final UUID SERIAL_PORT = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");

    record State(boolean running, String device, String message, BatteryProtocol.Levels levels, String island) {}

    static State state = new State(false, "Baseus BC1", "请选择已配对的 BC1 耳机", null, "开启监听后检测");
    static Consumer<State> listener;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
    private final AtomicReference<BluetoothSocket> activeSocket = new AtomicReference<>();
    private final Map<Integer, BluetoothProfile> audioProfiles = new HashMap<>();
    private final Runnable refresh = this::poll;
    private volatile int generation;
    private boolean active;
    private boolean registered;
    private boolean reading;
    private boolean connected;
    private boolean announced;
    private String address;
    private String deviceName = "Baseus BC1";
    private String island = "正在检测权限";
    private BluetoothAdapter adapter;
    private ConnectPopup popup;

    private final BroadcastReceiver connectionChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction()) &&
                    intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_ON) {
                requestProfiles();
            }
            schedule(400);
        }
    };

    private final BluetoothProfile.ServiceListener profiles = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int type, BluetoothProfile proxy) {
            if (!active) {
                closeProfile(type, proxy);
                return;
            }
            audioProfiles.put(type, proxy);
            schedule(300);
        }

        @Override public void onServiceDisconnected(int type) {
            audioProfiles.remove(type);
            if (active) schedule(300);
        }
    };

    static boolean bluetoothAllowed(Context context) {
        String permission = Build.VERSION.SDK_INT >= 31
                ? Manifest.permission.BLUETOOTH_CONNECT : Manifest.permission.BLUETOOTH;
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onCreate() {
        super.onCreate();
        popup = new ConnectPopup(this, main);
        BluetoothManager bluetooth = getSystemService(BluetoothManager.class);
        adapter = bluetooth == null ? null : bluetooth.getAdapter();
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                STATUS_CHANNEL, "左右耳电量", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(
                CONNECT_CHANNEL, "BC1 连接提醒", NotificationManager.IMPORTANCE_HIGH));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String selected = intent.getStringExtra(EXTRA_ADDRESS);
        if (!BluetoothAdapter.checkBluetoothAddress(selected) || !bluetoothAllowed(this)) {
            publish(new State(false, deviceName, "需要选择 BC1 并允许附近设备", null, island));
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!active) {
            try {
                Notification waiting = statusNotification("等待 BC1 蓝牙音频连接", null, false);
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(MONITOR_ID, waiting, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                } else {
                    startForeground(MONITOR_ID, waiting);
                }
                active = true;
                registerProfileEvents();
                requestProfiles();
            } catch (IllegalStateException | SecurityException error) {
                publish(new State(false, deviceName, "系统未允许启动监听", null, island));
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        if (!selected.equals(address)) {
            resetConnection();
            address = selected;
            deviceName = "Baseus BC1";
        }
        if (!reading) poll();
        return START_NOT_STICKY;
    }

    private void registerProfileEvents() {
        IntentFilter filter = new IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(connectionChanges, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(connectionChanges, filter);
        registered = true;
    }

    private void requestProfiles() {
        if (adapter == null || !bluetoothAllowed(this)) return;
        if (!audioProfiles.containsKey(BluetoothProfile.A2DP)) adapter.getProfileProxy(this, profiles, BluetoothProfile.A2DP);
        if (!audioProfiles.containsKey(BluetoothProfile.HEADSET)) adapter.getProfileProxy(this, profiles, BluetoothProfile.HEADSET);
    }

    private void poll() {
        if (!active || address == null) return;
        if (!bluetoothAllowed(this)) {
            publish(new State(false, deviceName, "附近设备权限已关闭", null, island));
            stopSelf();
            return;
        }
        BluetoothDevice device = null;
        try {
            for (BluetoothProfile profile : audioProfiles.values()) {
                for (BluetoothDevice candidate : profile.getConnectedDevices()) {
                    if (address.equals(candidate.getAddress())) device = candidate;
                }
            }
            if (device != null && device.getName() != null) deviceName = device.getName();
        } catch (SecurityException lostPermission) {
            stopSelf();
            return;
        }
        if (device == null) {
            if (connected) resetConnection();
            display("等待 BC1 蓝牙音频连接", null, false);
            schedule(12_000);
            return;
        }
        boolean newlyConnected = !connected;
        connected = true;
        if (reading) {
            schedule(900);
            return;
        }
        if (newlyConnected || state.levels() == null) display("正在读取左右耳电量", null, false);
        final BluetoothDevice target = device;
        final int request = generation;
        reading = true;
        reader.execute(() -> sample(target, request));
    }

    private void sample(BluetoothDevice device, int request) {
        BatteryProtocol.Levels levels = null;
        String message = "读取成功";
        boolean focus = false;
        BluetoothSocket socket = null;
        ScheduledFuture<?> timeout = null;
        try {
            if (request != generation) return;
            socket = device.createRfcommSocketToServiceRecord(SERIAL_PORT);
            activeSocket.set(socket);
            if (request != generation) return;
            final BluetoothSocket pending = socket;
            timeout = deadlines.schedule(() -> close(pending), 5, TimeUnit.SECONDS);
            socket.connect();
            socket.getOutputStream().write(BatteryProtocol.query());
            socket.getOutputStream().flush();
            levels = BatteryProtocol.read(socket.getInputStream());
            if (!levels.hasReading()) message = "耳机未返回可用电量";
        } catch (IOException | SecurityException | RejectedExecutionException error) {
            message = "未读到电量。请确认 BC1 已连接手机，合盒再取出耳机后点「立即读取」。";
        } finally {
            if (timeout != null) timeout.cancel(false);
            if (socket != null) activeSocket.compareAndSet(socket, null);
            close(socket);
        }
        if (request == generation) focus = XiaomiIsland.available(this);
        BatteryProtocol.Levels result = levels;
        String detail = message;
        boolean focusAllowed = focus;
        main.post(() -> {
            if (!active || request != generation) return;
            reading = false;
            island = focusAllowed ? "系统已允许焦点通知" : "系统未开放本应用的焦点通知";
            boolean show = result != null && result.hasReading();
            display(detail, show ? result : null, focusAllowed);
            if (show && !announced) {
                announced = true;
                if (!popup.show(deviceName, result)) connectionNotice(result);
            }
            schedule(show ? 60_000 : 30_000);
        });
    }

    private void resetConnection() {
        generation++;
        connected = false;
        announced = false;
        reading = false;
        close(activeSocket.getAndSet(null));
        if (popup != null) popup.remove();
        getSystemService(NotificationManager.class).cancel(CONNECT_ID);
    }

    private void schedule(long delay) {
        main.removeCallbacks(refresh);
        if (active) main.postDelayed(refresh, delay);
    }

    private void display(String detail, BatteryProtocol.Levels levels, boolean focus) {
        State current = new State(true, deviceName, detail, levels, island);
        if (!current.equals(state)) {
            publish(current);
            getSystemService(NotificationManager.class).notify(MONITOR_ID, statusNotification(detail, levels, focus));
        }
    }

    private static void publish(State updated) {
        state = updated;
        if (listener != null) listener.accept(updated);
    }

    private PendingIntent openApp() {
        Intent activity = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, activity, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification statusNotification(String detail, BatteryProtocol.Levels levels, boolean focus) {
        Intent stop = new Intent(this, BatteryService.class).setAction(ACTION_STOP);
        PendingIntent stopAction = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        String text = levels != null ? levels.text() : connected ? "电量暂不可读" : "等待 BC1 连接";
        Notification notification = new Notification.Builder(this, STATUS_CHANNEL)
                .setSmallIcon(R.drawable.ic_bc1_battery)
                .setContentTitle(deviceName).setContentText(text)
                .setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(openApp())
                .addAction(new Notification.Action.Builder(null, "停止监听", stopAction).build())
                .build();
        if (focus && levels != null) XiaomiIsland.decorate(this, notification, deviceName, levels);
        return notification;
    }

    private void connectionNotice(BatteryProtocol.Levels levels) {
        Notification notice = new Notification.Builder(this, CONNECT_CHANNEL)
                .setSmallIcon(R.drawable.ic_bc1_battery)
                .setContentTitle(deviceName + " 已连接").setContentText(levels.text())
                .setShowWhen(false).setContentIntent(openApp()).setTimeoutAfter(5_000).build();
        getSystemService(NotificationManager.class).notify(CONNECT_ID, notice);
    }

    private static void close(BluetoothSocket socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) {}
    }

    private void closeProfile(int profile, BluetoothProfile proxy) {
        try { if (adapter != null) adapter.closeProfileProxy(profile, proxy); } catch (SecurityException ignored) {}
    }

    @Override public void onDestroy() {
        active = false;
        main.removeCallbacksAndMessages(null);
        resetConnection();
        reader.shutdownNow();
        deadlines.shutdownNow();
        if (registered) unregisterReceiver(connectionChanges);
        audioProfiles.forEach(this::closeProfile);
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (state.running()) publish(new State(false, deviceName, "监听已停止", null, island));
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

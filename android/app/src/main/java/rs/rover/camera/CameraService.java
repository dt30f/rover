package rs.rover.camera;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

public final class CameraService extends Service {
    static final String EXTRA_ADDRESS = "address";
    static final String EXTRA_KEY = "key";
    static final String INACTIVE = "Prenos je zaustavljen";
    private static final String STOP = "rs.rover.camera.STOP";
    private static final String CHANNEL = "camera_stream";
    private static final int NOTIFICATION_ID = 1;

    static volatile String status = INACTIVE;
    static volatile boolean running;
    private final Handler main = new Handler(Looper.getMainLooper());
    private CameraCapture camera;
    private FrameSender sender;
    private PowerManager.WakeLock wakeLock;
    private boolean active;
    private volatile String uploadStatus;

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active) return START_NOT_STICKY;
        try {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                throw new IllegalArgumentException("Dozvoli pristup kameri da bi prenos počeo.");
            }
            StreamConfig config = StreamConfig.parse(intent.getStringExtra(EXTRA_ADDRESS), intent.getStringExtra(EXTRA_KEY));
            NotificationManager notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "Prenos kamere", NotificationManager.IMPORTANCE_LOW));
            status = "Pokretanje kamere…";
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(NOTIFICATION_ID, notification());
            }
            active = true;
            running = true;
            keepCpuAwake();
            sender = new FrameSender(config, this::reportUpload, this::fail);
            camera = new CameraCapture(this, sender::offer, this::fail);
            sender.start();
            camera.start();
        } catch (IllegalArgumentException e) {
            status = e.getMessage();
            stopSelf();
        } catch (RuntimeException e) {
            status = "Pokreni prenos dok je aplikacija otvorena i kamera dozvoljena.";
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @SuppressLint("WakelockTimeout") // Held for the explicitly started stream, released on stop.
    private void keepCpuAwake() {
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Rover:CameraStream");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    private Notification notification() {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, CameraService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_camera_status)
                .setContentTitle("Rover kamera")
                .setContentText(status)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, "Zaustavi", stop).build())
                .build();
    }

    private void reportUpload(String message) {
        if (message.equals(uploadStatus)) return;
        uploadStatus = message;
        main.post(() -> {
            if (!active) return;
            status = message;
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification());
        });
    }

    private void fail(String message) {
        main.post(() -> {
            if (!active) return;
            active = false;
            status = message;
            stopSelf();
        });
    }

    @Override public void onDestroy() {
        if (sender != null) sender.close();
        if (camera != null) camera.close();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (active) status = INACTIVE;
        active = false;
        running = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}

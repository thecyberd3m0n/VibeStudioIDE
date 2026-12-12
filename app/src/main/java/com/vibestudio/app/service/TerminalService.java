package com.vibestudio.app.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.vibestudio.app.R;
import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.terminal.TerminalSessionManager;

public class TerminalService extends Service {

    private static final String TAG = "TerminalService";
    private static final String CHANNEL_ID = "terminal_foreground_service_channel";
    private static final int NOTIFICATION_ID = 2001;

    public static final String ACTION_START = "com.vibestudio.app.service.TerminalService.START";
    public static final String ACTION_STOP = "com.vibestudio.app.service.TerminalService.STOP";
    public static final String ACTION_EXIT = "com.vibestudio.app.service.TerminalService.EXIT";

    private PowerManager.WakeLock mWakeLock;

    public static void start(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, TerminalService.class);
        intent.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(intent);
            } else {
                appCtx.startService(intent);
            }
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Failed to start TerminalService", e);
        }
    }

    public static void stop(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, TerminalService.class);
        intent.setAction(ACTION_STOP);
        try {
            appCtx.startService(intent);
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Failed to stop TerminalService", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        acquireWakeLock();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP.equals(action)) {
                releaseWakeLock();
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            } else if (ACTION_EXIT.equals(action)) {
                LogViewerService.getInstance().i(TAG, "User requested exit via notification action");
                TerminalSessionManager.getInstance().closeAllSessions();
                releaseWakeLock();
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
        }

        Notification notification = createNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                int serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
                startForeground(NOTIFICATION_ID, notification, serviceType);
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Failed startForeground with type, falling back", e);
                startForeground(NOTIFICATION_ID, notification);
            }
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        acquireWakeLock();

        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Debian Linux Subsystem",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("Keeps the Debian Linux environment, background processes, and IDE workspace active");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification createNotification() {
        Intent exitIntent = new Intent(this, TerminalService.class);
        exitIntent.setAction(ACTION_EXIT);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent exitPendingIntent = PendingIntent.getService(this, 0, exitIntent, pendingFlags);

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPendingIntent = PendingIntent.getActivity(this, 1, openIntent, pendingFlags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("VibeStudio IDE — Debian Linux Subsystem")
                .setContentText("Debian Linux environment and background services are active")
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setLargeIcon(getNotificationLargeIcon())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setOngoing(true)
                .setContentIntent(openPendingIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", exitPendingIntent);
        return builder.build();
    }

    private Bitmap getNotificationLargeIcon() {
        try {
            Drawable drawable = ContextCompat.getDrawable(this, R.drawable.ic_launcher_foreground);
            if (drawable == null) return null;
            int size = 128;
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(0xFF121212);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(canvas);
            return bitmap;
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Failed to render large notification icon", e);
            return null;
        }
    }

    private synchronized void acquireWakeLock() {
        if (mWakeLock == null || !mWakeLock.isHeld()) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeStudio:TerminalWakeLock");
                mWakeLock.acquire();
                LogViewerService.getInstance().i(TAG, "Acquired Terminal Partial WakeLock");
            }
        }
    }

    private synchronized void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            try {
                mWakeLock.release();
                LogViewerService.getInstance().i(TAG, "Released Terminal Partial WakeLock");
            } catch (Exception ignored) {}
            mWakeLock = null;
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        releaseWakeLock();
    }
}

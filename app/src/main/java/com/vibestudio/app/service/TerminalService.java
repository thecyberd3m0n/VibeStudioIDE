package com.vibestudio.app.service;

import android.app.ActivityManager;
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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.vibestudio.app.R;
import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.lsp.LanguageServerManager;
import com.vibestudio.app.proot.ProotProcessManager;
import com.vibestudio.app.terminal.TerminalSessionManager;

public class TerminalService extends Service {

    private static final String TAG = "TerminalService";
    private static final String CHANNEL_ID = "terminal_foreground_service_channel";
    private static final int NOTIFICATION_ID = 2001;

    public static final String ACTION_START = "com.vibestudio.app.service.TerminalService.START";
    public static final String ACTION_EXIT = "com.vibestudio.app.service.TerminalService.EXIT";

    private static volatile boolean sActive;

    private PowerManager.WakeLock mWakeLock;
    private boolean mIsForeground;
    private boolean mExitRequested;

    public static synchronized void start(Context context) {
        if (context == null || sActive) return;
        sActive = true;
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, TerminalService.class);
        intent.setAction(ACTION_START);
        try {
            appCtx.startForegroundService(intent);
        } catch (Exception e) {
            sActive = false;
            LogViewerService.getInstance().e(TAG, "Failed to start TerminalService", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sActive = true;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Debian Linux Subsystem", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Keeps the Debian Linux environment, background processes, and IDE workspace active");
            nm.createNotificationChannel(channel);
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VibeStudio:TerminalWakeLock");
            mWakeLock.acquire();
            LogViewerService.getInstance().i(TAG, "Acquired Terminal Partial WakeLock");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_EXIT.equals(intent.getAction())) {
            LogViewerService.getInstance().i(TAG, "User requested exit via notification action");
            mExitRequested = true;
            sActive = false;
            LanguageServerManager.getInstance().shutdown();
            ProotProcessManager.getInstance().closeAllProcesses();
            TerminalSessionManager.getInstance().closeAllSessions();
            stopForeground(STOP_FOREGROUND_REMOVE);
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) {
                    task.finishAndRemoveTask();
                }
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        if (mIsForeground) return START_STICKY;

        Notification notification = createNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        mIsForeground = true;
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification createNotification() {
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent exitPendingIntent = PendingIntent.getService(
                this, 0, new Intent(this, TerminalService.class).setAction(ACTION_EXIT), pendingFlags);
        PendingIntent openPendingIntent = PendingIntent.getActivity(
                this, 1,
                new Intent(this, MainActivity.class).setFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                pendingFlags);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("VibeStudio IDE — Debian Linux Subsystem")
                .setContentText("Debian Linux environment and background services are active")
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setLargeIcon(getNotificationLargeIcon())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setOngoing(true)
                .setContentIntent(openPendingIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", exitPendingIntent)
                .build();
    }

    private Bitmap getNotificationLargeIcon() {
        try {
            Drawable drawable = ContextCompat.getDrawable(this, R.drawable.ic_launcher_foreground);
            if (drawable == null) return null;
            Bitmap bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(0xFF121212);
            drawable.setBounds(0, 0, 128, 128);
            drawable.draw(canvas);
            return bitmap;
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Failed to render large notification icon", e);
            return null;
        }
    }

    @Override
    public void onDestroy() {
        sActive = false;
        mIsForeground = false;
        if (mWakeLock != null && mWakeLock.isHeld()) {
            try {
                mWakeLock.release();
                LogViewerService.getInstance().i(TAG, "Released Terminal Partial WakeLock");
            } catch (Exception ignored) {}
            mWakeLock = null;
        }
        super.onDestroy();
        if (mExitRequested) {
            new Handler(Looper.getMainLooper()).post(() -> System.exit(0));
        }
    }
}

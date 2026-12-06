// Virexon. SPDX-License-Identifier: AGPL-3.0-or-later
package com.winlator.cmod.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.winlator.cmod.R;
import com.winlator.cmod.XServerDisplayActivity;

/**
 * Foreground service keeping active Wine/X11 sessions alive across app switches.
 */
public class VirexonSessionService extends Service {

    private static final String CHANNEL_ID = "virexon_session_channel";
    private static final int NOTIFICATION_ID = 4201;

    public static final String ACTION_START = "dev.kryvanta.virexon.session.START";
    public static final String ACTION_STOP = "dev.kryvanta.virexon.session.STOP";
    public static final String EXTRA_TITLE = "extra_title";
    public static final String EXTRA_SUBTITLE = "extra_subtitle";
    public static final String EXTRA_TARGET_ACTIVITY = "extra_target_activity";

    @Nullable
    public static volatile Runnable onStopRequested;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            Runnable cb = onStopRequested;
            if (cb != null) cb.run();
            return START_NOT_STICKY;
        }

        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        if (title == null || title.isEmpty()) title = getString(R.string.app_name);
        String subtitle = intent != null ? intent.getStringExtra(EXTRA_SUBTITLE) : null;
        if (subtitle == null || subtitle.isEmpty()) subtitle = getString(R.string.session_notification_running);

        String targetActivityClass = intent != null ? intent.getStringExtra(EXTRA_TARGET_ACTIVITY) : null;
        ensureChannel();
        Notification notification = buildNotification(title, subtitle, targetActivityClass);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void ensureChannel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.session_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String title, String subtitle, @Nullable String targetActivityClass) {
        Class<?> resumeClass = com.winlator.cmod.VirexonVmDisplayActivity.class.getName().equals(targetActivityClass)
                ? com.winlator.cmod.VirexonVmDisplayActivity.class
                : XServerDisplayActivity.class;
        Intent resumeIntent = new Intent(this, resumeClass);
        resumeIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPending = PendingIntent.getActivity(
                this,
                0,
                resumeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, VirexonSessionService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this,
                1,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.icon_run)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPending)
                .addAction(0, getString(R.string.stop_session), stopPending)
                .build();
    }

    public static void start(Context context, String title, String subtitle) {
        start(context, title, subtitle, XServerDisplayActivity.class.getName());
    }

    public static void start(Context context, String title, String subtitle, String targetActivityClass) {
        Intent intent = new Intent(context, VirexonSessionService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_SUBTITLE, subtitle);
        intent.putExtra(EXTRA_TARGET_ACTIVITY, targetActivityClass);
        try {
            context.startForegroundService(intent);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, VirexonSessionService.class));
        } catch (Throwable ignored) {
        }
    }
}

package com.stog.app.record;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.stog.app.MainActivity;
import com.stog.app.R;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground location recording for an active trip record session; stops when the user pauses or ends the session. */
public final class RecordLocationService extends Service {
    private static final String CHANNEL = "record_session";
    private static final int NOTIFICATION_ID = 1201;
    private static final long INTERVAL_MS = 30_000;
    private static final float MIN_DISTANCE_M = 15f;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private FusedLocationProviderClient locations;
    private final LocationCallback callback = new LocationCallback() {
        @Override public void onLocationResult(LocationResult result) { for (Location location : result.getLocations()) store(location); }
    };

    public static void start(Context context) { ContextCompat.startForegroundService(context, new Intent(context, RecordLocationService.class)); }
    public static void stop(Context context) { context.stopService(new Intent(context, RecordLocationService.class)); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        RecordSessionStore.Snapshot session = new RecordSessionStore(this).snapshot();
        if (session == null || !"ACTIVE".equals(session.status())) { stopSelf(); return START_NOT_STICKY; }
        Notification notification = notification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        else startForeground(NOTIFICATION_ID, notification);
        if (locations == null) {
            locations = LocationServices.getFusedLocationProviderClient(this);
            try {
                locations.requestLocationUpdates(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MS).setMinUpdateDistanceMeters(MIN_DISTANCE_M).build(),
                    callback, Looper.getMainLooper());
            } catch (SecurityException missingPermission) { stopSelf(); }
        }
        return START_STICKY;
    }

    private void store(Location location) {
        Context context = getApplicationContext();
        io.execute(() -> {
            RecordSessionStore sessions = new RecordSessionStore(context);
            RecordSessionStore.Snapshot session = sessions.snapshot();
            if (session == null || !"ACTIVE".equals(session.status())) return;
            RecordSample sample = new RecordSample();
            sample.sessionId = session.sessionId(); sample.seq = sessions.nextSeq();
            sample.latitude = location.getLatitude(); sample.longitude = location.getLongitude();
            sample.accuracyM = location.hasAccuracy() ? location.getAccuracy() : 9999;
            sample.recordedAt = Instant.ofEpochMilli(location.getTime()).toString();
            RecordDatabase.get(context).samples().insert(sample);
            RecordUploadWorker.enqueue(context);
        });
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.record_channel_name), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_cell_24).setContentTitle(getString(R.string.record_notification_title))
            .setContentText(getString(R.string.record_notification_body)).setOngoing(true).setContentIntent(open).build();
    }

    @Override public void onDestroy() {
        if (locations != null) locations.removeLocationUpdates(callback);
        io.shutdown();
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}

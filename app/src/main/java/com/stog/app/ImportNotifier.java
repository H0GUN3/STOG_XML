package com.stog.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.stog.app.auth.AuthApiClient;

/**
 * Tells the user on the phone itself, right after a share, what STOG found: a map share is already finished when it is accepted, and
 * an Instagram job usually finishes within seconds, so the receiver polls the job briefly instead of waiting for the in-app bell.
 */
final class ImportNotifier {
    static final String EXTRA_IMPORT_JOB = "com.stog.app.IMPORT_JOB";
    private static final String CHANNEL = "place_import";
    private static final long POLL_MILLIS = 1_500;
    private static final int MAX_POLLS = 40;

    private ImportNotifier() { }

    static void watch(Context app, AuthApiClient api, AuthApiClient.ImportJob job) {
        if (job == null || job.jobId() == null) return;
        if (finished(job)) { notify(app, job); return; }
        Handler main = new Handler(Looper.getMainLooper());
        poll(app, api, job.jobId(), main, 0);
    }

    private static void poll(Context app, AuthApiClient api, String jobId, Handler main, int attempt) {
        if (attempt >= MAX_POLLS) return;
        main.postDelayed(() -> api.placeImport(jobId, result -> {
            AuthApiClient.ImportJob job = result.job();
            if (result.outcome() == AuthApiClient.ImportOutcome.SUCCESS && job != null && finished(job)) notify(app, job);
            else if (result.outcome() == AuthApiClient.ImportOutcome.SUCCESS || result.outcome() == AuthApiClient.ImportOutcome.RETRYABLE_ERROR) poll(app, api, jobId, main, attempt + 1);
        }), POLL_MILLIS);
    }

    private static boolean finished(AuthApiClient.ImportJob job) { return "DONE".equals(job.status()) || "FAILED".equals(job.status()); }

    private static void notify(Context app, AuthApiClient.ImportJob job) {
        int count = job.candidates() == null ? 0 : job.candidates().size();
        String text;
        if (!"DONE".equals(job.status())) text = app.getString(R.string.notification_place_import_failed);
        else if (count == 0) text = app.getString(R.string.notification_place_import_empty);
        else if (count == 1) text = app.getString(R.string.place_import_notice_one, job.candidates().get(0).name());
        else text = app.getString(R.string.place_import_notice_many, job.candidates().get(0).name(), count);
        show(app, job.jobId(), text);
    }

    /** One phone notification per import job; the polling result and the server push replace each other instead of doubling. */
    static void show(Context app, String jobId, String text) {
        NotificationManagerCompat manager = NotificationManagerCompat.from(app);
        if (!manager.areNotificationsEnabled()) { Toast.makeText(app, text, Toast.LENGTH_LONG).show(); return; }
        if (Build.VERSION.SDK_INT >= 26) {
            app.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, app.getString(R.string.place_import_channel_name), NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(app, MainActivity.class).putExtra(EXTRA_IMPORT_JOB, jobId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(app, jobId.hashCode(), open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            manager.notify(jobId, 0, new NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_cell_24)
                .setContentTitle(app.getString(R.string.place_import_notification_title)).setContentText(text).setOnlyAlertOnce(true)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(tap).setAutoCancel(true).build());
        } catch (SecurityException denied) {
            Toast.makeText(app, text, Toast.LENGTH_LONG).show();
        }
    }
}

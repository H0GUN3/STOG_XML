package com.stog.app;

import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.lifecycle.Lifecycle;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.stog.app.auth.AuthApiClient;

import java.io.File;

/**
 * APP-UPDATE: asks the server for the latest release when the app starts (and when an update push is tapped), shows what changed,
 * and only after the user agrees downloads the APK and opens the system installer, which still asks once more and refuses an APK
 * signed with a different key. "Later" quiets the same version for a day.
 */
final class AppUpdate {
    static final String EXTRA_CHECK = "com.stog.app.CHECK_UPDATE";
    private static final String APK = "application/vnd.android.package-archive";
    private static final String PREFS = "app_update";
    private static final long SNOOZE_MILLIS = 24L * 60 * 60 * 1000;
    private static final String FILE_NAME = "STOG-update.apk";
    private static long downloadId = -1;

    private AppUpdate() { }

    static void check(AppCompatActivity activity, boolean force) {
        Context app = activity.getApplicationContext();
        StogApplication.api(app).json("GET", "/api/app/latest", null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS || result.body() == null) return;
            String version = result.body().optString("version_name", "");
            String notes = result.body().optString("notes", "");
            String apk = result.body().optString("apk_url", "");
            if (!newer(version, BuildConfig.VERSION_NAME) || !apk.startsWith("https://github.com/")) return;
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!force && version.equals(prefs.getString("snoozed_version", null))
                    && System.currentTimeMillis() - prefs.getLong("snoozed_at", 0) < SNOOZE_MILLIS) return;
            if (activity.isFinishing() || activity.isDestroyed() || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
            Runnable snooze = () -> prefs.edit().putString("snoozed_version", version).putLong("snoozed_at", System.currentTimeMillis()).apply();
            AppWindowBars.show(new MaterialAlertDialogBuilder(activity).setTitle(activity.getString(R.string.app_update_title, version))
                .setMessage(notes.isEmpty() ? activity.getString(R.string.app_update_body_default) : notes)
                .setNegativeButton(R.string.app_update_later, (dialog, which) -> snooze.run())
                .setOnCancelListener(dialog -> snooze.run())
                .setPositiveButton(R.string.app_update_now, (dialog, which) -> download(app, version, apk)).create());
        });
    }

    /** True when {@code candidate} ("v0.1.8" or "0.1.8") is a later x.y.z than {@code current}; anything unparsable is never newer. */
    static boolean newer(String candidate, String current) {
        int[] a = parse(candidate), b = parse(current);
        if (a == null || b == null) return false;
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return a[i] > b[i];
        return false;
    }

    private static int[] parse(String version) {
        if (version == null || !version.matches("v?\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")) return null;
        String[] parts = version.replaceFirst("^v", "").split("\\.");
        return new int[] { Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]) };
    }

    private static void download(Context app, String version, String apk) {
        DownloadManager downloads = app.getSystemService(DownloadManager.class);
        File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (downloads == null || dir == null) { Toast.makeText(app, R.string.app_update_failed, Toast.LENGTH_LONG).show(); return; }
        // A second tap restarts the download instead of racing two writers into the same file.
        if (downloadId != -1) downloads.remove(downloadId);
        File file = new File(dir, FILE_NAME);
        if (file.exists() && !file.delete()) { Toast.makeText(app, R.string.app_update_failed, Toast.LENGTH_LONG).show(); return; }
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(apk)).setMimeType(APK)
            .setTitle(app.getString(R.string.app_update_download_title, version))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, FILE_NAME);
        long id = downloads.enqueue(request);
        downloadId = id;
        ContextCompat.registerReceiver(app, new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                app.unregisterReceiver(this);
                if (downloadId == id) downloadId = -1;
                install(app, downloads, id, file);
            }
        }, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED);
        Toast.makeText(app, R.string.app_update_downloading, Toast.LENGTH_SHORT).show();
    }

    private static void install(Context app, DownloadManager downloads, long id, File file) {
        boolean done = false;
        try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor != null && cursor.moveToFirst()) {
                done = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL;
            }
        }
        if (!done || !file.isFile()) { Toast.makeText(app, R.string.app_update_failed, Toast.LENGTH_LONG).show(); return; }
        Uri uri = Build.VERSION.SDK_INT >= 24 ? FileProvider.getUriForFile(app, app.getPackageName() + ".updates", file) : Uri.fromFile(file);
        Intent open = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            app.startActivity(open);
        } catch (ActivityNotFoundException | SecurityException blocked) {
            Toast.makeText(app, R.string.app_update_failed, Toast.LENGTH_LONG).show();
        }
    }
}

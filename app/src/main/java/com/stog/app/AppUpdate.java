package com.stog.app;

import android.app.DownloadManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Lifecycle;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.DialogAppUpdateBinding;
import com.stog.app.databinding.ItemAppUpdateChangeBinding;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * APP-UPDATE: once the user is signed in (the check needs the session) asks the server for the latest release, shows its fixes
 * and improvements, and only after the user taps "update" downloads the APK and installs it through a
 * PackageInstaller session. On Android 12+ a self-update needs no further prompt; older versions and a first install without the
 * "install unknown apps" grant fall back to the system confirmation. "Later" quiets the same version for a day.
 */
final class AppUpdate {
    private static final String PREFS = "app_update";
    private static final long SNOOZE_MILLIS = 24L * 60 * 60 * 1000;
    private static final String FILE_NAME = "STOG-update.apk";
    private static final int MAX_SHOWN_CHANGES = 6;
    private static long downloadId = -1;

    private AppUpdate() { }

    static void check(FragmentActivity activity, boolean force) {
        Context app = activity.getApplicationContext();
        StogApplication.api(app).jsonBackground("GET", "/api/app/latest?current=" + Uri.encode(BuildConfig.VERSION_NAME), null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS || result.body() == null) return;
            String version = result.body().optString("version_name", "");
            String notes = result.body().optString("notes", "");
            String apk = result.body().optString("apk_url", "");
            if (!newer(version, BuildConfig.VERSION_NAME) || !apk.startsWith("https://github.com/")) return;
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!force && version.equals(prefs.getString("snoozed_version", null))
                    && System.currentTimeMillis() - prefs.getLong("snoozed_at", 0) < SNOOZE_MILLIS) return;
            if (activity.isFinishing() || activity.isDestroyed() || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
            show(activity, version, notes, apk, prefs);
        });
    }

    private static void show(FragmentActivity activity, String version, String notes, String apk, SharedPreferences prefs) {
        Context app = activity.getApplicationContext();
        DialogAppUpdateBinding view = DialogAppUpdateBinding.inflate(activity.getLayoutInflater());
        view.appUpdateVersion.setText(activity.getString(R.string.app_update_version, version));
        List<String> items = changes(notes);
        int shown = Math.min(items.size(), MAX_SHOWN_CHANGES);
        for (int index = 0; index < shown; index++) {
            ItemAppUpdateChangeBinding row = ItemAppUpdateChangeBinding.inflate(activity.getLayoutInflater(), view.appUpdateItems, true);
            row.appUpdateChangeNumber.setText(String.valueOf(index + 1));
            row.appUpdateChangeText.setText(items.get(index));
        }
        if (items.size() > shown) {
            ItemAppUpdateChangeBinding more = ItemAppUpdateChangeBinding.inflate(activity.getLayoutInflater(), view.appUpdateItems, true);
            more.appUpdateChangeNumber.setText("");
            more.appUpdateChangeText.setText(activity.getString(R.string.app_update_more, items.size() - shown));
        }
        Runnable snooze = () -> prefs.edit().putString("snoozed_version", version).putLong("snoozed_at", System.currentTimeMillis()).apply();
        AlertDialog card = new MaterialAlertDialogBuilder(activity).setView(view.getRoot()).setOnCancelListener(dialog -> snooze.run()).create();
        view.appUpdateLater.setOnClickListener(ignored -> { snooze.run(); card.dismiss(); });
        view.appUpdateNow.setOnClickListener(ignored -> { card.dismiss(); download(app, version, apk); });
        AppWindowBars.show(card);
    }

    /** One line per bullet under the release notes' "고친 문제" / "개선" headings (or "바뀐 점"), fixes first; install steps are left out. */
    static List<String> changes(String notes) {
        List<String> items = new ArrayList<>();
        boolean wanted = false;
        for (String raw : notes.split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("- ")) { if (wanted) items.add(line.substring(2)); continue; }
            wanted = line.contains("고친 문제") || line.contains("개선") || line.contains("바뀐 점");
        }
        return items;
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
        if (downloads == null || dir == null) { toast(app, R.string.app_update_failed); return; }
        // A second tap restarts the download instead of racing two writers into the same file.
        if (downloadId != -1) downloads.remove(downloadId);
        File file = new File(dir, FILE_NAME);
        if (file.exists() && !file.delete()) { toast(app, R.string.app_update_failed); return; }
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(apk))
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
                if (!downloaded(downloads, id) || !file.isFile()) { toast(app, R.string.app_update_failed); return; }
                new Thread(() -> install(app, file), "stog-update").start();
            }
        }, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED);
        toast(app, R.string.app_update_downloading);
    }

    private static boolean downloaded(DownloadManager downloads, long id) {
        try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(id))) {
            return cursor != null && cursor.moveToFirst()
                && cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL;
        }
    }

    private static void install(Context app, File file) {
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        try {
            int sessionId = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                try (InputStream input = new FileInputStream(file); OutputStream output = session.openWrite(FILE_NAME, 0, file.length())) {
                    byte[] buffer = new byte[64 * 1024];
                    for (int read; (read = input.read(buffer)) != -1;) output.write(buffer, 0, read);
                    session.fsync(output);
                }
                Intent status = new Intent(app, StatusReceiver.class);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                session.commit(PendingIntent.getBroadcast(app, sessionId, status, flags).getIntentSender());
            }
        } catch (IOException | SecurityException failure) {
            toast(app, R.string.app_update_failed);
        }
    }

    private static void toast(Context app, int message) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }

    /** Installer result: opens the system confirmation when Android still needs one, reports a failure otherwise. */
    public static final class StatusReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_SUCCESS) return;
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent.class);
                if (confirm == null) { toast(context.getApplicationContext(), R.string.app_update_failed); return; }
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException | SecurityException blocked) {
                    toast(context.getApplicationContext(), R.string.app_update_failed);
                }
                return;
            }
            if (status != PackageInstaller.STATUS_FAILURE_ABORTED) toast(context.getApplicationContext(), R.string.app_update_failed);
        }
    }
}

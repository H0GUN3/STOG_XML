package com.stog.app;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/**
 * PUSH-001: receives the server's FCM data messages (one per in-app notification) and shows them in the phone's notification shade
 * even while STOG is closed. The device token is registered under the current sign-in; the server stops using it when that session
 * ends, and the token itself is deleted here whenever this device's session is cleared.
 */
public final class StogPushService extends FirebaseMessagingService {
    static final String EXTRA_OPEN_NOTIFICATIONS = "com.stog.app.OPEN_NOTIFICATIONS";
    static final String EXTRA_CHECK_UPDATE = "com.stog.app.CHECK_UPDATE";
    private static final String CHANNEL = "activity";
    /** Set only while the main screen is in front, so a new notice refreshes the bell at once instead of on the next fallback poll. */
    @androidx.annotation.Nullable private static volatile Runnable inAppNotice;

    static void listenInApp(@androidx.annotation.Nullable Runnable listener) { inAppNotice = listener; }

    static boolean configured() {
        return !BuildConfig.FIREBASE_APP_ID.isEmpty() && !BuildConfig.FIREBASE_API_KEY.isEmpty() && !BuildConfig.FIREBASE_PROJECT_ID.isEmpty()
            && !BuildConfig.FIREBASE_SENDER_ID.isEmpty();
    }

    static void initialize(Application app) {
        if (!configured() || !FirebaseApp.getApps(app).isEmpty()) return;
        FirebaseApp.initializeApp(app, new FirebaseOptions.Builder().setApplicationId(BuildConfig.FIREBASE_APP_ID).setApiKey(BuildConfig.FIREBASE_API_KEY)
            .setProjectId(BuildConfig.FIREBASE_PROJECT_ID).setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID).build());
    }

    static void register(Context context) {
        if (!configured()) return;
        Context app = context.getApplicationContext();
        FirebaseMessaging.getInstance().getToken().addOnSuccessListener(token -> upload(app, token));
    }

    /** The old account's token must not outlive its session on this device. */
    static void sessionCleared() {
        if (configured()) FirebaseMessaging.getInstance().deleteToken();
    }

    private static void upload(Context app, String token) {
        try {
            StogApplication.api(app).jsonBackground("PUT", "/api/notifications/push-token", new JSONObject().put("token", token), result -> { });
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public void onNewToken(@NonNull String token) { upload(getApplicationContext(), token); }

    @Override public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> data = message.getData();
        String type = data.get("type");
        if (type == null) return;
        if ("APP_UPDATE".equals(type)) {
            String version = data.getOrDefault("version_name", "");
            if (AppUpdate.newer(version, BuildConfig.VERSION_NAME)) {
                show("app_update", getString(R.string.notification_app_update, version), 2,
                    new Intent(this, MainActivity.class).putExtra(EXTRA_CHECK_UPDATE, true));
            }
            return;
        }
        Runnable listener = inAppNotice;
        if (listener != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(listener);
        String actor = data.getOrDefault("actor_name", "");
        if ("PLACE_IMPORTED".equals(type)) {
            String jobId = data.get("import_job_id");
            if (jobId != null) ImportNotifier.show(getApplicationContext(), jobId, importText(data));
            return;
        }
        String text = switch (type) {
            case "POST_LIKED" -> getString(R.string.notification_post_liked, actor);
            case "POST_COMMENTED" -> getString(R.string.notification_post_commented, actor, data.getOrDefault("comment_preview", ""));
            case "USER_FOLLOWED" -> getString(R.string.notification_user_followed, actor);
            case "TRIP_MEMBER_JOINED" -> getString(R.string.notification_trip_joined, actor, data.getOrDefault("trip_name", ""));
            default -> null;
        };
        if (text != null) show(data.getOrDefault("notification_id", type), text, 1,
            new Intent(this, MainActivity.class).putExtra(EXTRA_OPEN_NOTIFICATIONS, true));
    }

    private String importText(Map<String, String> data) {
        if (!"DONE".equals(data.get("import_status"))) return getString(R.string.notification_place_import_failed);
        int count;
        try { count = Integer.parseInt(data.getOrDefault("import_count", "0")); } catch (NumberFormatException malformed) { count = 0; }
        String first = data.get("import_first_name");
        if (count == 0) return getString(R.string.notification_place_import_empty);
        if (first == null) return getString(R.string.notification_place_imported, count);
        return count == 1 ? getString(R.string.place_import_notice_one, first) : getString(R.string.place_import_notice_many, first, count);
    }

    private void show(String tag, String text, int requestCode, Intent open) {
        NotificationManagerCompat manager = NotificationManagerCompat.from(this);
        if (!manager.areNotificationsEnabled()) return;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.push_channel_name), NotificationManager.IMPORTANCE_DEFAULT));
        }
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(this, requestCode, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            manager.notify(tag, 0, new NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_cell_24)
                .setContentTitle(getString(R.string.app_name)).setContentText(text).setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(tap).setAutoCancel(true).build());
        } catch (SecurityException denied) {
            // Notification permission was revoked between the check and the post; the in-app bell still has it.
        }
    }
}

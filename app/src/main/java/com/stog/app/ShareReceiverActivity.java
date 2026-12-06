package com.stog.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.trip.InvitationInput;
import com.stog.app.trip.TripViewModel;

import java.util.UUID;

/**
 * Share target without UI (LINK-IMPORT-002): an Instagram link is submitted in the background so the user stays in Instagram,
 * and the PLACE_IMPORTED notification brings them back. Invitations, other text and a signed-out session go to MainActivity.
 */
public final class ShareReceiverActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        CharSequence shared = Intent.ACTION_SEND.equals(intent.getAction()) ? intent.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        String text = shared == null ? null : shared.toString();
        String url = text == null || InvitationInput.containsLink(text) ? null : TripViewModel.instagramUrl(text);
        String shareText = null;
        if (url == null && text != null && !InvitationInput.containsLink(text)) { url = TripViewModel.mapShareUrl(text); shareText = url == null ? null : text; }
        if (url == null) forward(this, text);
        else {
            // Shown while this activity is still in front, so it appears over Instagram at once instead of after the network round trip.
            Toast.makeText(getApplicationContext(), sentMessage(getApplicationContext(), url), Toast.LENGTH_SHORT).show();
            submit(getApplicationContext(), url, shareText, text, UUID.randomUUID().toString(), true);
        }
        finish();
    }

    /** A cold process has no access token yet, so the first AUTH_ENDED restores the saved session once and retries the same request. */
    private static void submit(Context app, String url, String shareText, String text, String requestId, boolean mayRestore) {
        AuthApiClient api = StogApplication.api(app);
        api.createPlaceImport(url, shareText, requestId, result -> {
            switch (result.outcome()) {
                case SUCCESS -> ImportNotifier.watch(app, api, result.job());
                case AUTH_ENDED -> {
                    if (mayRestore) api.restore(restored -> { if (restored) submit(app, url, shareText, text, requestId, false); else forward(app, text); });
                    else forward(app, text);
                }
                case UNSUPPORTED_LINK -> Toast.makeText(app, R.string.place_import_invalid, Toast.LENGTH_LONG).show();
                case BUSY -> Toast.makeText(app, R.string.place_import_busy, Toast.LENGTH_LONG).show();
                default -> Toast.makeText(app, R.string.place_import_retry, Toast.LENGTH_LONG).show();
            }
        });
    }

    private static String sentMessage(Context app, String url) {
        if (url.startsWith("https://kko.to/")) return app.getString(R.string.place_import_share_sent_map, app.getString(R.string.place_import_source_kakao));
        if (url.startsWith("https://naver.me/")) return app.getString(R.string.place_import_share_sent_map, app.getString(R.string.place_import_source_naver));
        return app.getString(R.string.place_import_share_sent);
    }

    private static void forward(Context context, String text) {
        Intent main = new Intent(context, MainActivity.class).setAction(Intent.ACTION_SEND).setType("text/plain").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (text != null) main.putExtra(Intent.EXTRA_TEXT, text);
        context.startActivity(main);
    }
}

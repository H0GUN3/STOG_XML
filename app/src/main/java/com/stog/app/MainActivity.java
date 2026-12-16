package com.stog.app;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;

import com.stog.app.databinding.ActivityMainBinding;

public final class MainActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        lockPortraitOnPhones(this);
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        if (android.os.Build.VERSION.SDK_INT >= 29) getWindow().setStatusBarContrastEnforced(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);

        ActivityMainBinding binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        AppWindowBars.install(getWindow());
        getSupportFragmentManager().beginTransaction()
            .setPrimaryNavigationFragment(getSupportFragmentManager().findFragmentById(R.id.fragment_container))
            .commitNow();

        // Recents replays the task's first intent (an invite link, a notification) and a restored activity has no fragment view
        // yet, so only a fresh launch hands the intent on; it was already handled when the task started.
        boolean fromRecents = (getIntent().getFlags() & android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (savedInstanceState == null && !fromRecents) dispatchInvitationIntent(getIntent());
        if (savedInstanceState == null) OnboardingActivity.showOnce(this);
    }
    static void lockPortraitOnPhones(android.app.Activity activity) {
        activity.setRequestedOrientation(activity.getResources().getBoolean(R.bool.lock_portrait)
            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }
    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent); setIntent(intent); dispatchInvitationIntent(intent);
    }
    @Override protected void onResume() {
        super.onResume();
        // A Naver sign-in answer arrives through onNewIntent, which runs first; reaching here without one means the browser was closed.
        com.stog.app.auth.NaverLoginGateway.returned();
    }
    private void dispatchInvitationIntent(android.content.Intent intent) {
        if (intent == null) return;
        if (android.content.Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null
                && com.stog.app.auth.NaverLoginGateway.isAnswer(intent.getData())) {
            if (!com.stog.app.auth.NaverLoginGateway.receive(intent.getData()))
                android.widget.Toast.makeText(getApplicationContext(), R.string.auth_naver_retry, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        androidx.fragment.app.Fragment fragment = getSupportFragmentManager().findFragmentById(R.id.fragment_container);
        if (!(fragment instanceof MainFragment main)) return;
        if (intent.getBooleanExtra(StogPushService.EXTRA_CHECK_UPDATE, false)) { intent.removeExtra(StogPushService.EXTRA_CHECK_UPDATE); main.checkForUpdate(); return; }
        String importJob = intent.getStringExtra(ImportNotifier.EXTRA_IMPORT_JOB);
        if (importJob != null) { intent.removeExtra(ImportNotifier.EXTRA_IMPORT_JOB); main.openImportJob(importJob); return; }
        if (intent.getBooleanExtra(StogPushService.EXTRA_OPEN_NOTIFICATIONS, false)) {
            intent.removeExtra(StogPushService.EXTRA_OPEN_NOTIFICATIONS); main.openNotifications(); return;
        }
        if (android.content.Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            CharSequence text = intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT);
            if (text != null && com.stog.app.trip.InvitationInput.containsLink(text.toString())) main.receiveInvitation(text.toString());
            else if (text != null) main.receiveSharedLink(text.toString());
            intent.setAction(null);
            return;
        }
        if (android.content.Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            main.receiveInvitation(intent.getData().toString());
        }
    }
}

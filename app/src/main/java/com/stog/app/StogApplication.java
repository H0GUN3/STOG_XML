package com.stog.app;

import android.app.Application;
import android.content.Context;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.auth.SecureRefreshStore;

public final class StogApplication extends Application {
    private AuthApiClient api;

    @Override public void onCreate() {
        super.onCreate();
        StogPushService.initialize(this);
        if (StogPushService.configured()) CrashReports.install();
        if (!BuildConfig.KAKAO_NATIVE_APP_KEY.isEmpty()) com.kakao.sdk.common.KakaoSdk.init(this, BuildConfig.KAKAO_NATIVE_APP_KEY);
    }

    /** One client per process: screens and background record upload share the access token and a single refresh rotation. */
    public static synchronized AuthApiClient api(Context context) {
        StogApplication application = (StogApplication) context.getApplicationContext();
        if (application.api == null) {
            application.api = new AuthApiClient(AppConfig.serverBaseUri(), new SecureRefreshStore(application));
            application.api.setImageDiskCache(new java.io.File(application.getCacheDir(), "images"));
            application.api.setScreenCache(new java.io.File(application.getCacheDir(), "screens"));
            application.api.setSessionClearedListener(() -> {
                com.stog.app.record.RecordUploadWorker.discardAll(application);
                StogPushService.sessionCleared();
            });
        }
        return application.api;
    }
}

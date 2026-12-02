package com.stog.app;

import android.app.Application;
import android.content.Context;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.auth.SecureRefreshStore;

public final class StogApplication extends Application {
    private AuthApiClient api;

    /** One client per process: screens and background record upload share the access token and a single refresh rotation. */
    public static synchronized AuthApiClient api(Context context) {
        StogApplication application = (StogApplication) context.getApplicationContext();
        if (application.api == null) {
            application.api = new AuthApiClient(AppConfig.serverBaseUri(), new SecureRefreshStore(application));
            application.api.setImageDiskCache(new java.io.File(application.getCacheDir(), "images"));
        }
        return application.api;
    }
}

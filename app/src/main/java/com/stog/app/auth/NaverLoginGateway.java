package com.stog.app.auth;

import android.app.Activity;

import com.navercorp.nid.NidOAuth;
import com.navercorp.nid.core.data.errorcode.NidOAuthErrorCode;
import com.navercorp.nid.oauth.util.NidOAuthCallback;

import java.lang.ref.WeakReference;

public final class NaverLoginGateway implements AuthStateMachine.ProviderGateway {
    private final WeakReference<Activity> activity;

    public NaverLoginGateway(Activity activity) { this.activity = new WeakReference<>(activity); }

    @Override public String provider() { return "naver"; }

    @Override public void login(AuthStateMachine.LoginCallback callback) {
        Activity host = activity.get();
        if (host == null || host.isFinishing()) {
            callback.cancelled();
            return;
        }
        NidOAuth.INSTANCE.requestLogin(host, new NidOAuthCallback() {
            @Override public void onSuccess() {
                String token = NidOAuth.INSTANCE.getAccessToken();
                if (token == null || token.isEmpty()) callback.failed();
                else callback.succeeded(token);
            }
            @Override public void onFailure(String errorCode, String errorDescription) {
                if (NidOAuth.INSTANCE.getLastErrorCode() == NidOAuthErrorCode.CLIENT_USER_CANCEL) callback.cancelled();
                else callback.failed();
            }
        });
    }

    @Override public void cleanup(AuthStateMachine.CompletionCallback callback) {
        NidOAuth.INSTANCE.logout(new NidOAuthCallback() {
            @Override public void onSuccess() { callback.completed(true); }
            @Override public void onFailure(String errorCode, String errorDescription) { callback.completed(false); }
        });
    }
}

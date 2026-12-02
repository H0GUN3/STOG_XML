package com.stog.app.auth;

import android.app.Activity;

import com.kakao.sdk.auth.model.OAuthToken;
import com.kakao.sdk.common.model.ClientError;
import com.kakao.sdk.common.model.ClientErrorCause;
import com.kakao.sdk.user.UserApiClient;

import java.lang.ref.WeakReference;

import kotlin.Unit;
import kotlin.jvm.functions.Function2;

/**
 * Kakao sign-in for the auth state machine: KakaoTalk first, the Kakao account web flow when KakaoTalk is missing or fails
 * for a reason other than the user cancelling. Only the Kakao access token leaves this class; the server verifies it.
 */
public final class KakaoLoginGateway implements AuthStateMachine.ProviderGateway {
    @Override public String provider() { return "kakao"; }

    private final WeakReference<Activity> activity;

    public KakaoLoginGateway(Activity activity) { this.activity = new WeakReference<>(activity); }

    @Override public void login(AuthStateMachine.LoginCallback callback) {
        Activity host = activity.get();
        if (host == null || host.isFinishing()) {
            callback.cancelled();
            return;
        }
        UserApiClient client = UserApiClient.getInstance();
        if (!client.isKakaoTalkLoginAvailable(host)) {
            client.loginWithKakaoAccount(host, finish(callback));
            return;
        }
        client.loginWithKakaoTalk(host, (token, error) -> {
            if (error == null || cancelled(error)) return finish(callback).invoke(token, error);
            Activity current = activity.get();
            if (current == null || current.isFinishing()) callback.cancelled();
            else client.loginWithKakaoAccount(current, finish(callback));
            return Unit.INSTANCE;
        });
    }

    @Override public void cleanup(AuthStateMachine.CompletionCallback callback) {
        UserApiClient.getInstance().logout(error -> {
            callback.completed(error == null);
            return Unit.INSTANCE;
        });
    }

    private static Function2<OAuthToken, Throwable, Unit> finish(AuthStateMachine.LoginCallback callback) {
        return (token, error) -> {
            if (token != null && error == null) callback.succeeded(token.getAccessToken());
            else if (cancelled(error)) callback.cancelled();
            else callback.failed();
            return Unit.INSTANCE;
        };
    }

    private static boolean cancelled(Throwable error) {
        return error instanceof ClientError clientError && clientError.getReason() == ClientErrorCause.Cancelled;
    }
}

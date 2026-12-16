package com.stog.app.auth;

import android.app.Activity;
import android.content.Context;

import androidx.core.content.ContextCompat;
import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import java.lang.ref.WeakReference;

public final class GoogleLoginGateway implements AuthStateMachine.ProviderGateway {
    private final WeakReference<Activity> activity;
    private final Context application;
    private final String webClientId;

    public GoogleLoginGateway(Activity activity, String webClientId) {
        this.activity = new WeakReference<>(activity);
        this.application = activity.getApplicationContext();
        this.webClientId = webClientId;
    }

    @Override public String provider() { return "google"; }

    @Override public void login(AuthStateMachine.LoginCallback callback) {
        Activity host = activity.get();
        if (host == null || host.isFinishing()) {
            callback.cancelled();
            return;
        }
        GetCredentialRequest request = new GetCredentialRequest.Builder()
                .addCredentialOption(new GetSignInWithGoogleOption.Builder(webClientId).build())
                .build();
        CredentialManager.create(host).getCredentialAsync(host, request, null, ContextCompat.getMainExecutor(host),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override public void onResult(GetCredentialResponse response) {
                        Credential credential = response.getCredential();
                        if (credential instanceof CustomCredential
                                && GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
                            callback.succeeded(GoogleIdTokenCredential.createFrom(credential.getData()).getIdToken());
                        } else {
                            callback.failed();
                        }
                    }
                    @Override public void onError(GetCredentialException error) {
                        if (error instanceof GetCredentialCancellationException) callback.cancelled();
                        else callback.failed();
                    }
                });
    }

    /** Some devices answer the clear request on a binder thread despite the executor, so the result is moved to the main thread before it reaches the screen state. */
    @Override public void cleanup(AuthStateMachine.CompletionCallback callback) {
        java.util.concurrent.Executor main = ContextCompat.getMainExecutor(application);
        CredentialManager.create(application).clearCredentialStateAsync(new ClearCredentialStateRequest(), null, main,
                new CredentialManagerCallback<Void, ClearCredentialException>() {
                    @Override public void onResult(Void result) { main.execute(() -> callback.completed(true)); }
                    @Override public void onError(ClearCredentialException error) { main.execute(() -> callback.completed(false)); }
                });
    }
}

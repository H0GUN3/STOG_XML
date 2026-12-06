package com.stog.app.auth;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.stog.app.R;
import com.stog.app.StogApplication;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class AccountViewModel extends ViewModel {
    public record Status(boolean hasPassword, List<String> providers, String requiredTerms, String agreedTerms) {
        public boolean needsTerms() { return !requiredTerms.equals(agreedTerms); }
        public boolean linked(String provider) { return providers.contains(provider); }
        public boolean lastMethod() { return providers.size() + (hasPassword ? 1 : 0) <= 1; }
    }
    /** {@code message} is a string resource for the last failed action, or 0. */
    public record State(Status status, boolean busy, int message) {}

    private final AuthApiClient api;
    private boolean signedInSeen;
    private final MutableLiveData<State> state = new MutableLiveData<>(new State(null, false, 0));

    private AccountViewModel(AuthApiClient api) { this.api = api; }

    public LiveData<State> state() { return state; }

    /**
     * Records whether an account is signed in and answers true only when that changed. It lives here, not in a fragment field,
     * so rebuilding the screen (font size, language, restore) is not mistaken for a new login that wipes the open screens.
     */
    public boolean markSignedIn(boolean signedIn) {
        boolean changed = signedIn != signedInSeen;
        signedInSeen = signedIn;
        return changed;
    }

    public void load() {
        api.json("GET", "/api/me/account", null, result -> {
            Status status = result.outcome() == AuthApiClient.JsonOutcome.SUCCESS ? parse(result.body()) : null;
            State current = state.getValue();
            state.setValue(new State(status != null ? status : current.status(), false, 0));
        });
    }

    /** {@code finished} runs once the server answered, so the provider session can be closed only after the token was used. */
    public void link(String provider, String providerToken, Runnable finished) {
        JSONObject body = new JSONObject();
        try { body.put("provider_token", providerToken); } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        change("PUT", "/api/me/identities/" + provider, body, finished);
    }

    public void unlink(String provider) { change("DELETE", "/api/me/identities/" + provider, null, null); }

    public void agreeTerms() {
        State current = state.getValue();
        if (current.status() == null) return;
        JSONObject body = new JSONObject();
        try { body.put("version", current.status().requiredTerms()); } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        change("PUT", "/api/me/terms", body, null);
    }

    public void providerFailed() { setBusy(false, R.string.account_link_failed); }
    public void providerStarted() { setBusy(true, 0); }
    public void providerCancelled() { setBusy(false, 0); }

    public void deleteAccount(Consumer<Boolean> done) {
        setBusy(true, 0);
        api.json("DELETE", "/api/me", null, result -> {
            boolean deleted = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            setBusy(false, deleted ? 0 : R.string.account_delete_failed);
            // The account is gone on the server, so the device copy goes too even if the screen that asked has already closed.
            if (deleted) api.logout(revoked -> {});
            done.accept(deleted);
        });
    }

    public void clear() { state.setValue(new State(null, false, 0)); }

    private void change(String method, String path, JSONObject body, Runnable finished) {
        setBusy(true, 0);
        api.json(method, path, body, result -> {
            if (finished != null) finished.run();
            boolean ok = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            setBusy(false, ok ? 0 : message(result.errorCode()));
            if (ok) load();
        });
    }

    private void setBusy(boolean busy, int message) {
        State current = state.getValue();
        state.setValue(new State(current.status(), busy, message));
    }

    private static int message(String code) {
        if (code == null) return R.string.account_change_failed;
        return switch (code) {
            case "IDENTITY_IN_USE" -> R.string.account_identity_in_use;
            case "PROVIDER_ALREADY_LINKED" -> R.string.account_provider_already_linked;
            case "LAST_LOGIN_METHOD" -> R.string.account_last_method;
            default -> R.string.account_change_failed;
        };
    }

    private static Status parse(JSONObject body) {
        if (body == null) return null;
        JSONArray array = body.optJSONArray("providers");
        List<String> providers = new ArrayList<>();
        for (int index = 0; array != null && index < array.length(); index++) providers.add(array.optString(index));
        String agreed = body.isNull("agreed_terms_version") ? "" : body.optString("agreed_terms_version");
        return new Status(body.optBoolean("has_password"), List.copyOf(providers), body.optString("required_terms_version"), agreed);
    }

    public static final class Factory implements ViewModelProvider.Factory {
        private final Context context;
        public Factory(Context context) { this.context = context.getApplicationContext(); }
        @NonNull @Override public <T extends ViewModel> T create(@NonNull Class<T> modelClass) {
            return modelClass.cast(new AccountViewModel(StogApplication.api(context)));
        }
    }
}

package com.stog.app.auth;

import java.util.Objects;

/** Credential-free finite state owner for native session restoration and auth submission. */
public final class AuthStateMachine {
    public enum Kind {
        MISSING_CONFIGURATION,
        RESTORING,
        SIGNED_OUT,
        SIGNED_OUT_LOGIN,
        SIGNED_OUT_SIGNUP,
        LAUNCHING_LOGIN,
        EXCHANGING,
        SUBMITTING_LOGIN,
        SUBMITTING_SIGNUP,
        SIGNED_IN,
        SIGNED_IN_CLEANUP_UNCONFIRMED,
        ERROR,
        ERROR_CLEANUP_UNCONFIRMED,
        CLEANING_UP_PROVIDER,
        LOGGING_OUT,
        SIGNED_OUT_REVOKE_UNCONFIRMED
    }

    public record State(Kind kind, String errorCode) {
        public State(Kind kind) { this(kind, null); }
    }
    public interface CompletionCallback { void completed(boolean succeeded); }
    public interface AuthCallback { void completed(boolean succeeded, String errorCode); }
    public interface LoginCallback {
        void succeeded(String providerAccessToken);
        void cancelled();
        void failed();
    }
    public interface ProviderGateway {
        /** Path segment of the server exchange endpoint: kakao, google, or naver. */
        default String provider() { return "kakao"; }
        void login(LoginCallback callback);
        /** The provider sign-in for linking to the signed-in account. Providers whose server flow tells the two apart override it. */
        default void link(LoginCallback callback) { login(callback); }
        void cleanup(CompletionCallback callback);
    }
    public interface SessionGateway {
        void restore(CompletionCallback callback);
        default void login(String username, String password, AuthCallback callback) { callback.completed(false, "INVALID_REQUEST"); }
        default void signup(String username, String password, String displayName, String realName, AuthCallback callback) { callback.completed(false, "INVALID_REQUEST"); }
        default void exchange(String providerAccessToken, CompletionCallback callback) { callback.completed(false); }
        default void exchange(String provider, String providerToken, CompletionCallback callback) {
            if ("kakao".equals(provider)) exchange(providerToken, callback);
            else callback.completed(false);
        }
        void logout(CompletionCallback callback);
    }
    public interface StateListener { void changed(State state); }

    static final String PROVIDER_LOGIN_FAILED = "PROVIDER_LOGIN_FAILED:login";

    private final boolean configured;
    private final SessionGateway session;
    private final java.util.Map<String, ProviderGateway> gateways = new java.util.HashMap<>();
    private ProviderGateway active;
    private StateListener listener;
    private State state;
    private long attempt;

    public AuthStateMachine(boolean configured, SessionGateway session) {
        this.configured = configured;
        this.session = Objects.requireNonNull(session);
        state = new State(configured ? Kind.SIGNED_OUT_LOGIN : Kind.MISSING_CONFIGURATION, null);
    }
    public AuthStateMachine(boolean configured, ProviderGateway gateway, SessionGateway session) {
        this(configured, session);
        gateways.put(gateway.provider(), gateway);
    }

    public synchronized State state() { return state; }

    public synchronized void setStateListener(StateListener value) {
        listener = value;
        value.changed(state);
    }

    public synchronized void cancelPending() {
        attempt++;
        if (state.kind() == Kind.SUBMITTING_LOGIN || state.kind() == Kind.SUBMITTING_SIGNUP || state.kind() == Kind.RESTORING) {
            update(Kind.SIGNED_OUT_LOGIN, null);
        }
    }
    public synchronized void cancelPendingLogin() { cancelPending(); }
    public synchronized void setGateway(ProviderGateway gateway) { gateways.put(gateway.provider(), gateway); }
    public synchronized void clearGateways() { gateways.clear(); }
    public synchronized boolean hasGateway(String provider) { return gateways.containsKey(provider); }

    public void providerCleanup(String provider) {
        ProviderGateway gateway;
        synchronized (this) { gateway = gateways.get(provider); }
        if (gateway != null) gateway.cleanup(ignored -> { });
    }

    /** Runs only the provider sign-in, for linking a provider to the signed-in account; the session is not touched. */
    public boolean providerLogin(String provider, LoginCallback callback) {
        ProviderGateway gateway;
        synchronized (this) { gateway = gateways.get(provider); }
        if (gateway == null) return false;
        gateway.link(callback);
        return true;
    }

    public void start() {
        final long current;
        synchronized (this) {
            if (!configured || state.kind() != Kind.SIGNED_OUT_LOGIN) return;
            current = ++attempt;
            update(Kind.RESTORING, null);
        }
        session.restore(succeeded -> {
            synchronized (AuthStateMachine.this) {
                if (attempt != current) return;
                update(succeeded ? Kind.SIGNED_IN : Kind.SIGNED_OUT_LOGIN, null);
            }
        });
    }

    public synchronized void showLogin() {
        if (state.kind() == Kind.SIGNED_IN || state.kind() == Kind.LOGGING_OUT || state.kind() == Kind.MISSING_CONFIGURATION) return;
        ++attempt;
        update(Kind.SIGNED_OUT_LOGIN, null);
    }

    public synchronized void showSignup() {
        if (state.kind() == Kind.SIGNED_IN || state.kind() == Kind.LOGGING_OUT || state.kind() == Kind.MISSING_CONFIGURATION) return;
        ++attempt;
        update(Kind.SIGNED_OUT_SIGNUP, null);
    }

    public void login(String username, String password) {
        final long current;
        synchronized (this) {
            if (!configured || !(state.kind() == Kind.SIGNED_OUT_LOGIN || state.kind() == Kind.ERROR
                    || state.kind() == Kind.SIGNED_OUT_REVOKE_UNCONFIRMED)) return;
            current = ++attempt;
            update(Kind.SUBMITTING_LOGIN, null);
        }
        session.login(username, password, (succeeded, errorCode) -> completeNative(current, Kind.SIGNED_OUT_LOGIN, succeeded, errorCode));
    }

    public void login() { login("kakao"); }

    public void login(String provider) {
        final long current;
        final ProviderGateway gateway;
        synchronized (this) {
            gateway = gateways.get(provider);
            if (!configured || !(state.kind() == Kind.SIGNED_OUT || state.kind() == Kind.SIGNED_OUT_LOGIN
                    || state.kind() == Kind.ERROR || state.kind() == Kind.SIGNED_OUT_REVOKE_UNCONFIRMED) || gateway == null) return;
            current = ++attempt;
            active = gateway;
            update(Kind.LAUNCHING_LOGIN, null);
        }
        gateway.login(new LoginCallback() {
            @Override public void succeeded(String token) {
                synchronized (AuthStateMachine.this) {
                    if (attempt != current) return;
                    update(Kind.EXCHANGING, null);
                }
                session.exchange(gateway.provider(), token, exchanged -> legacyExchangeCompleted(current, exchanged));
            }
            @Override public void cancelled() { legacyFinish(current, Kind.SIGNED_OUT_LOGIN); }
            @Override public void failed() { legacyFinish(current, Kind.ERROR, PROVIDER_LOGIN_FAILED); }
        });
    }

    public void signup(String username, String password, String displayName, String realName) {
        final long current;
        synchronized (this) {
            if (!configured || !(state.kind() == Kind.SIGNED_OUT_SIGNUP || state.kind() == Kind.ERROR)) return;
            current = ++attempt;
            update(Kind.SUBMITTING_SIGNUP, null);
        }
        session.signup(username, password, displayName, realName,
                (succeeded, errorCode) -> completeNative(current, Kind.SIGNED_OUT_SIGNUP, succeeded, errorCode));
    }

    public synchronized void localError(boolean signup, String errorCode) {
        if (state.kind() == Kind.SIGNED_IN || state.kind() == Kind.LOGGING_OUT || state.kind() == Kind.MISSING_CONFIGURATION) return;
        ++attempt;
        update(Kind.ERROR, errorCode + (signup ? ":signup" : ":login"));
    }

    public synchronized void sessionEnded() {
        if (state.kind() == Kind.SIGNED_IN || state.kind() == Kind.SIGNED_IN_CLEANUP_UNCONFIRMED) {
            ++attempt;
            update(Kind.SIGNED_OUT_LOGIN, null);
        }
    }

    public void logout() {
        final long current;
        synchronized (this) {
            if (state.kind() != Kind.SIGNED_IN && state.kind() != Kind.SIGNED_IN_CLEANUP_UNCONFIRMED) return;
            current = ++attempt;
            update(Kind.LOGGING_OUT, null);
        }
        session.logout(revoked -> {
            synchronized (AuthStateMachine.this) {
                if (attempt == current) update(revoked ? Kind.SIGNED_OUT_LOGIN : Kind.SIGNED_OUT_REVOKE_UNCONFIRMED, null);
            }
        });
    }

    private void completeNative(long current, Kind fallback, boolean succeeded, String errorCode) {
        synchronized (this) {
            if (attempt != current) return;
            update(succeeded ? Kind.SIGNED_IN : Kind.ERROR,
                    succeeded ? null : errorCode + (fallback == Kind.SIGNED_OUT_SIGNUP ? ":signup" : ":login"));
        }
    }

    public void retryProviderCleanup() {
        final long current;
        final ProviderGateway gateway;
        synchronized (this) {
            if (state.kind() != Kind.ERROR_CLEANUP_UNCONFIRMED || active == null) return;
            current = ++attempt;
            gateway = active;
            update(Kind.CLEANING_UP_PROVIDER, null);
        }
        gateway.cleanup(cleaned -> legacyFinish(current, cleaned ? Kind.ERROR : Kind.ERROR_CLEANUP_UNCONFIRMED));
    }

    private void legacyExchangeCompleted(long current, boolean exchanged) {
        final ProviderGateway gateway;
        synchronized (this) {
            if (attempt != current) return;
            gateway = active;
            if (gateway == null) {
                update(exchanged ? Kind.SIGNED_IN : Kind.ERROR, exchanged ? null : PROVIDER_LOGIN_FAILED);
                return;
            }
        }
        if (!exchanged) {
            gateway.cleanup(cleaned -> legacyFinish(current, cleaned ? Kind.ERROR : Kind.ERROR_CLEANUP_UNCONFIRMED,
                    PROVIDER_LOGIN_FAILED));
        } else {
            gateway.cleanup(ignoredProviderLogout -> legacyFinish(current, Kind.SIGNED_IN));
        }
    }

    private void legacyFinish(long current, Kind kind) { legacyFinish(current, kind, null); }

    private synchronized void legacyFinish(long current, Kind kind, String errorCode) {
        if (attempt == current) update(kind, errorCode);
    }

    private void update(Kind kind, String errorCode) {
        state = new State(kind, errorCode);
        if (listener != null) listener.changed(state);
    }
}

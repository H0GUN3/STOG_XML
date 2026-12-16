package com.stog.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.MenuItemCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.color.MaterialColors;
import com.stog.app.auth.AuthStateMachine;
import com.stog.app.auth.AuthViewModel;
import com.stog.app.databinding.FragmentMainBinding;
import com.stog.app.trip.TripCreateFragment;
import com.stog.app.trip.TripDetailFragment;
import com.stog.app.trip.TripJoinFragment;
import com.stog.app.trip.TripListFragment;
import com.stog.app.trip.TripViewModel;
import com.stog.app.record.RecordCameraFragment;
import com.stog.app.record.RecordComposeFragment;
import com.stog.app.trip.PlaceImportFragment;
import com.stog.app.trip.PlaceSearchFragment;
import com.stog.app.trip.PlaceDetailFragment;
import com.stog.app.trip.TripEditFragment;
import com.stog.app.trip.TripMembersFragment;
import com.stog.app.social.SocialViewModel;

/** Auth gate and the two real signed-in roots. Child trip flows remain owned by this fragment. */
public final class MainFragment extends Fragment {
    private FragmentMainBinding binding;
    private AuthViewModel auth;
    private TripViewModel trips;
    private SocialViewModel social;
    private com.stog.app.auth.AccountViewModel account;
    private boolean bulkTerms;
    /** Push refreshes the bell when it arrives; the poll only covers a missed push. Without Firebase it is the only source. */
    private static final long UNREAD_POLL_MILLIS = StogPushService.configured() ? 120_000 : 20_000;
    private long unreadCount;
    @Nullable private Integer bellInk;
    private final android.os.Handler unreadPoll = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable pollUnread = new Runnable() {
        @Override public void run() {
            if (signedIn && social != null) social.refreshUnread();
            unreadPoll.postDelayed(this, UNREAD_POLL_MILLIS);
        }
    };
    private final Runnable pushArrived = () -> { if (isResumed() && this.signedIn && social != null) social.refreshUnread(); };
    private String pendingInvitationInput;
    private String pendingSharedText;
    private boolean signedIn;
    private boolean updateTapped;
    private boolean signedOutSeen;
    private boolean heroPage;
    /** Discover's header stays flat (no shadow under the logo line), a user decision of 2026-11-30. */
    private boolean flatHeader;
    private int heroTitle;
    private Boolean photoChrome;
    private final int[] chromeLocation = new int[2];
    private final ViewTreeObserver.OnPreDrawListener chromeListener = this::syncPhotoChrome;
    /** Android lets only the focused app read the clipboard, so the copied-invite check waits for window focus. */
    private final ViewTreeObserver.OnWindowFocusChangeListener clipboardListener = focused -> { if (focused) offerCopiedInvitation(); };
    private static final String INVITE_CLIPBOARD_PREFS = "invite_clipboard";
    private static final String INVITE_CLIPBOARD_OFFERED = "offered_sha256";
    private final boolean[] signupEdited = new boolean[4];
    private final boolean[] signupValidated = new boolean[4];
    private final androidx.fragment.app.FragmentManager.OnBackStackChangedListener toolbarListener = this::updateToolbar;
    private final androidx.activity.result.ActivityResultLauncher<String> notificationPermission =
        registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), granted -> { });

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentMainBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        auth = new ViewModelProvider(requireActivity(), new AuthViewModel.Factory(requireContext())).get(AuthViewModel.class);
        trips = new ViewModelProvider(this, new TripViewModel.Factory(this, auth.api())).get(TripViewModel.class);
        if (pendingInvitationInput != null) auth.rememberInvitation(pendingInvitationInput);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        social.unread().observe(getViewLifecycleOwner(), this::showUnread);
        account = new ViewModelProvider(requireActivity(), new com.stog.app.auth.AccountViewModel.Factory(requireContext()))
                .get(com.stog.app.auth.AccountViewModel.class);
        account.state().observe(getViewLifecycleOwner(), this::renderTerms);
        for (android.widget.CompoundButton box : termsBoxes()) box.setOnCheckedChangeListener((button, checked) -> {
            if (!bulkTerms) syncTerms();
        });
        binding.termsAll.setOnClickListener(ignored -> {
            boolean all = binding.termsAll.isChecked();
            bulkTerms = true;
            for (android.widget.CompoundButton box : termsBoxes()) box.setChecked(all);
            bulkTerms = false;
            syncTerms();
        });
        binding.termsServiceView.setOnClickListener(ignored -> openUrl(R.string.auth_terms_url));
        binding.termsPrivacyView.setOnClickListener(ignored -> openUrl(R.string.auth_privacy_url));
        binding.termsLocationView.setOnClickListener(ignored -> openUrl(R.string.auth_location_terms_url));
        binding.termsAgree.setOnClickListener(ignored -> account.agreeTerms());
        binding.termsDecline.setOnClickListener(ignored -> logout());
        binding.authSwitchMode.setOnClickListener(ignored -> {
            if (signupMode(auth.state().getValue())) selectLogin();
            else selectSignup();
        });
        binding.authPrimaryAction.setOnClickListener(ignored -> submit());
        auth.attach(requireActivity());
        binding.authSocialKakao.setOnClickListener(ignored -> socialLogin("kakao"));
        binding.authSocialNaver.setOnClickListener(ignored -> socialLogin("naver"));
        binding.authSocialGoogle.setOnClickListener(ignored -> socialLogin("google"));
        binding.authTermsLink.setOnClickListener(ignored -> openUrl(R.string.auth_terms_url));
        binding.authPrivacyLink.setOnClickListener(ignored -> openUrl(R.string.auth_privacy_url));
        watchSignupField(0, binding.authUsername);
        watchSignupField(1, binding.authPassword);
        watchSignupField(2, binding.authDisplayName);
        watchSignupField(3, binding.authPasswordConfirm);
        // MainActivity already pads the content above the system bars; without this the bar adds the gesture inset a second time.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.productNavigation, (bar, insets) -> insets);
        binding.productNavigation.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.record_camera_fab) {
                open(new RecordCameraFragment());
                return false;
            } else if (id == R.id.destination_home) showRoot(new HomeFragment(), "home");
            else if (id == R.id.destination_trips) showRoot(new TripListFragment(), "trips");
            else if (id == R.id.destination_discover) showRoot(new DiscoverFragment(), "discover");
            else showRoot(new AccountFragment(), "account");
            return true;
        });
        View cameraTab = binding.productNavigation.findViewById(R.id.record_camera_fab);
        ((ViewGroup) cameraTab.getParent()).setClipChildren(false);
        cameraTab.setBackgroundResource(R.drawable.ashell_camera_focus);
        cameraTab.setForegroundGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cameraTab.setForeground(requireContext().getDrawable(R.drawable.ashell_camera_tab));
        binding.cameraTabHost.addOnLayoutChangeListener((host, l, t, r, b, ol, ot, or, ob) -> {
            Rect hit = new Rect();
            cameraTab.getDrawingRect(hit);
            binding.cameraTabHost.offsetDescendantRectToMyCoords(cameraTab, hit);
            int width = Math.min(hit.width(), getResources().getDimensionPixelSize(R.dimen.camera_tab_face_width));
            int left = hit.centerX() - width / 2;
            hit.set(left, 0, left + width, hit.bottom);
            host.setTouchDelegate(new TouchDelegate(hit, cameraTab) {
                @Override public boolean onTouchEvent(@NonNull MotionEvent event) {
                    return cameraTab.isEnabled() && super.onTouchEvent(event);
                }
            });
        });
        // The root reserves system bars once; Material must not add a second bottom inset.
        ViewCompat.setOnApplyWindowInsetsListener(binding.productNavigation, (nav, insets) -> insets);
        ViewCompat.setOnApplyWindowInsetsListener(view, (root, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int bottom = Math.max(bars.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom);
            root.setPadding(bars.left, 0, bars.right, bottom);
            updateShellVisibility(getChildFragmentManager().findFragmentById(R.id.trip_product_container), insets);
            binding.ashellHeader.setPadding(0, bars.top, 0, 0);
            setTopMargin(binding.authScroll, bars.top);
            updateContentInset();
            return insets;
        });
        view.getViewTreeObserver().addOnPreDrawListener(chromeListener);
        view.getViewTreeObserver().addOnWindowFocusChangeListener(clipboardListener);
        ViewCompat.requestApplyInsets(view);
        binding.productToolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_search) {
                openHomePlaceSearch();
                return true;
            }
            if (item.getItemId() == R.id.action_compose) {
                openPostCompose();
                return true;
            }
            if (item.getItemId() == R.id.action_import) {
                openPlaceImport();
                return true;
            }
            if (item.getItemId() == R.id.action_more) {
                Fragment current = getChildFragmentManager().findFragmentById(R.id.trip_product_container);
                if (current instanceof AccountFragment) ((AccountFragment) current).showMoreSheet();
                else if (current instanceof TripDetailFragment) ((TripDetailFragment) current).showMoreMenu();
                return true;
            }
            if (item.getItemId() == R.id.action_notifications) {
                openNotifications();
                return true;
            }
            return false;
        });
        binding.productToolbar.setNavigationOnClickListener(ignored -> {
            Fragment shown = getChildFragmentManager().findFragmentById(R.id.trip_product_container);
            if (shown instanceof PostComposeFragment compose && compose.stepBack()) {
                return;
            } else {
                getChildFragmentManager().popBackStack();
            }
        });
        getChildFragmentManager().addOnBackStackChangedListener(toolbarListener);
        auth.state().observe(getViewLifecycleOwner(), this::render);
        auth.start();
    }

    private void updateShellVisibility(@Nullable Fragment current, @Nullable WindowInsetsCompat insets) {
        boolean camera = current instanceof RecordCameraFragment;
        binding.ashellHeader.setVisibility(camera ? View.GONE : View.VISIBLE);
        int visibility = camera
                || (insets != null && insets.isVisible(WindowInsetsCompat.Type.ime())) ? View.GONE : View.VISIBLE;
        binding.cameraTabHost.setVisibility(visibility);
        binding.navigationDivider.setVisibility(visibility);
    }


    private void updateToolbar() {
        if (binding == null) return;
        Fragment current = getChildFragmentManager().findFragmentById(R.id.trip_product_container);
        updateShellVisibility(current, ViewCompat.getRootWindowInsets(binding.getRoot()));
        boolean nested = current != null && current.getTag() == null;
        boolean cameraAvailable = !(current instanceof RecordCameraFragment) && !(current instanceof RecordComposeFragment);
        View cameraTab = binding.productNavigation.findViewById(R.id.record_camera_fab);
        binding.productNavigation.getMenu().findItem(R.id.record_camera_fab).setEnabled(cameraAvailable);
        cameraTab.setAlpha(cameraAvailable ? 1f : 0f);
        cameraTab.setImportantForAccessibility(cameraAvailable ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int section = current instanceof HomeFragment ? R.id.destination_home
                : (current instanceof TripListFragment || current instanceof TripDetailFragment) ? R.id.destination_trips
                : current instanceof DiscoverFragment ? R.id.destination_discover
                : current instanceof AccountFragment ? R.id.destination_account : 0;
        if (section != 0) binding.productNavigation.getMenu().findItem(section).setChecked(true);
        boolean account = current instanceof AccountFragment && !nested;
        if (signedIn) social.refreshUnread();
        heroPage = signedIn && (current instanceof HomeFragment || current instanceof TripDetailFragment);
        heroTitle = current instanceof HomeFragment ? R.id.home_greeting : R.id.trip_detail_name;
        flatHeader = current instanceof DiscoverFragment;
        photoChrome = null;
        updateContentInset();
        // Every tab root has the same header: logo on the left, actions on the right, the bell always there (U-04).
        binding.productToolbar.getMenu().findItem(R.id.action_compose).setVisible(account || current instanceof DiscoverFragment);
        binding.productToolbar.getMenu().findItem(R.id.action_more).setVisible(current instanceof AccountFragment || current instanceof TripDetailFragment);
        androidx.appcompat.widget.Toolbar.LayoutParams logoParams =
                (androidx.appcompat.widget.Toolbar.LayoutParams) binding.productToolbarLogo.getLayoutParams();
        boolean recommend = current instanceof com.stog.app.trip.TripRecommendFragment;
        logoParams.gravity = recommend ? android.view.Gravity.CENTER : android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL;
        binding.productToolbarLogo.setLayoutParams(logoParams);
        binding.productToolbar.getMenu().findItem(R.id.action_search).setVisible(current instanceof HomeFragment);
        binding.productToolbar.getMenu().findItem(R.id.action_import).setVisible(current instanceof HomeFragment);
        if (nested) {
            binding.productToolbar.setNavigationIcon(R.drawable.ashell_back);
            binding.productToolbar.setNavigationContentDescription(R.string.navigate_back);
        } else {
            binding.productToolbar.setNavigationIcon((android.graphics.drawable.Drawable) null);
            binding.productToolbar.setNavigationContentDescription((CharSequence) null);
        }
        int title = R.string.app_name;
        if (current instanceof TripDetailFragment) title = R.string.trip_detail_toolbar;
        else if (current instanceof TripCreateFragment) title = R.string.trip_create_title;
        else if (current instanceof TripJoinFragment) title = R.string.trip_join_title;
        else if (current instanceof PlaceSearchFragment) title = R.string.place_search_title;
        else if (current instanceof PlaceDetailFragment) title = R.string.place_detail_toolbar;
        else if (current instanceof PlaceImportFragment) title = R.string.place_import_title;
        else if (current instanceof RecordCameraFragment) title = R.string.record_camera_title;
        else if (current instanceof RecordComposeFragment) title = R.string.record_compose_title;
        else if (current instanceof TripEditFragment) title = R.string.trip_edit_toolbar;
        else if (current instanceof TripMembersFragment) title = R.string.trip_members_toolbar;
        else if (current instanceof com.stog.app.trip.TripPhotosFragment) title = R.string.trip_photos_title;
        else if (current instanceof com.stog.app.trip.TripMapFragment) title = R.string.trip_map_title;
        else if (current instanceof NotificationsFragment) title = R.string.notifications_title;
        else if (current instanceof PostComposeFragment) title = R.string.post_compose_title;
        else if (current instanceof PhotoLocationFragment) title = R.string.photo_location_title;
        else if (current instanceof MyMapFragment) title = R.string.record_my_map;
        else if (current instanceof ProfileEditFragment) title = R.string.profile_edit_title;
        else if (current instanceof BlockedUsersFragment) title = R.string.blocked_users_title;
        else if (current instanceof AccountFragment && nested) title = R.string.profile_title;
        else if (current instanceof PostListFragment list) title = SocialViewModel.LIKED.equals(list.feedKey()) ? R.string.liked_posts_title : R.string.posts_title;
        boolean showLogo = title == R.string.app_name || recommend;
        binding.productToolbarLogo.setVisibility(showLogo ? View.VISIBLE : View.GONE);
        if (showLogo) binding.productToolbar.setTitle(null);
        else binding.productToolbar.setTitle(title);
        binding.productToolbar.setTitleCentered(current instanceof com.stog.app.trip.TripMapFragment);
        if (current instanceof com.stog.app.trip.TripMapFragment) {
            TripViewModel.DetailState detail = trips.detail().getValue();
            if (detail != null && detail.trip() != null && detail.trip().name() != null) binding.productToolbar.setTitle(detail.trip().name());
        }
        photoChrome = null;
        syncPhotoChrome();
    }

    private void updateContentInset() {
        int toolbar = binding.ashellHeader.getVisibility() == View.GONE || binding.productToolbar.getVisibility() == View.GONE ? 0
                : getResources().getDimensionPixelSize(R.dimen.ashell_toolbar_height);
        setTopMargin(binding.tripProductContainer, heroPage ? 0 : binding.ashellHeader.getPaddingTop() + toolbar);
    }

    private static void setTopMargin(View view, int top) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (params.topMargin != top) {
            params.topMargin = top;
            view.setLayoutParams(params);
        }
    }

    private boolean syncPhotoChrome() {
        if (binding == null) return true;
        boolean overPhoto = false;
        if (heroPage) {
            View scroll = binding.tripProductContainer.findViewById(R.id.a_hero_scroll);
            View sheet = scroll == null ? null : scroll.findViewById(R.id.a_hero_sheet);
            if (sheet != null && sheet.isShown()) {
                binding.ashellHeader.getLocationInWindow(chromeLocation);
                int toolbarBottom = chromeLocation[1] + binding.ashellHeader.getHeight();
                sheet.getLocationInWindow(chromeLocation);
                overPhoto = chromeLocation[1] > toolbarBottom;
                View title = scroll.findViewById(heroTitle);
                if (overPhoto && title != null && title.isShown()) {
                    title.getLocationInWindow(chromeLocation);
                    overPhoto = chromeLocation[1] > toolbarBottom;
                }
            }
        }
        if (photoChrome != null && photoChrome == overPhoto) return true;
        photoChrome = overPhoto;
        int surface = MaterialColors.getColor(binding.getRoot(), com.google.android.material.R.attr.colorSurface);
        int ink = overPhoto ? requireContext().getColor(R.color.stog_on_banner)
                : MaterialColors.getColor(binding.getRoot(), com.google.android.material.R.attr.colorOnSurface);
        binding.ashellHeader.setBackgroundColor(overPhoto ? Color.TRANSPARENT : surface);
        boolean flat = overPhoto || flatHeader;
        binding.ashellHeader.setElevation(flat ? 0 : getResources().getDimension(R.dimen.surface_elevation));
        binding.productToolbar.setTitleTextColor(ink);
        binding.productToolbar.setNavigationIconTint(ink);
        binding.productToolbarLogo.setImageTintList(ColorStateList.valueOf(ink));
        for (int i = 0; i < binding.productToolbar.getMenu().size(); i++) {
            android.view.MenuItem item = binding.productToolbar.getMenu().getItem(i);
            if (item.getItemId() != R.id.action_notifications) MenuItemCompat.setIconTintList(item, ColorStateList.valueOf(ink));
        }
        bellInk = ink;
        refreshBell();
        var controller = WindowCompat.getInsetsController(requireActivity().getWindow(), binding.getRoot());
        boolean lightSurface = MaterialColors.isColorLight(surface);
        controller.setAppearanceLightStatusBars(lightSurface && !overPhoto);
        controller.setAppearanceLightNavigationBars(lightSurface);
        return true;
    }

    /** Text shared from another app (an Instagram post link) opens the link import screen once signed in. */
    public void receiveSharedLink(String text) {
        pendingSharedText = text;
        if (signedIn && trips != null) openSharedLink();
    }

    private void openSharedLink() {
        trips.receiveSharedText(pendingSharedText);
        pendingSharedText = null;
        open(new PlaceImportFragment());
    }

    /**
     * A friend who installs the APK from the invite page loses the link on the way; the page copies it, so after sign-in the app
     * offers a copied invite link once per link (only a hash of the token is kept, never the token).
     */
    private void offerCopiedInvitation() {
        if (binding == null || !signedIn || pendingInvitationInput != null) return;
        android.content.ClipboardManager clipboard = requireContext().getSystemService(android.content.ClipboardManager.class);
        android.content.ClipDescription description = clipboard == null ? null : clipboard.getPrimaryClipDescription();
        if (description == null || !description.hasMimeType("text/*")) return;
        android.content.ClipData clip = clipboard.getPrimaryClip();
        CharSequence copied = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
        String raw = copied == null ? null : copied.toString();
        String token = com.stog.app.trip.InvitationInput.containsLink(raw) ? com.stog.app.trip.InvitationInput.parse(raw) : null;
        if (token == null) return;
        String key = sha256(token);
        android.content.SharedPreferences prefs = requireContext().getSharedPreferences(INVITE_CLIPBOARD_PREFS, Context.MODE_PRIVATE);
        if (key.equals(prefs.getString(INVITE_CLIPBOARD_OFFERED, null))) return;
        prefs.edit().putString(INVITE_CLIPBOARD_OFFERED, key).apply();
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.invite_clipboard_title).setMessage(R.string.invite_clipboard_body)
            .setPositiveButton(R.string.invite_clipboard_join, (dialog, which) -> { if (binding != null) receiveInvitation(raw); })
            .setNegativeButton(R.string.invite_clipboard_later, null).show();
    }

    /** Records an invite token (hash only) as already handled so the clipboard check stays quiet about it. */
    public static void markInvitationOffered(Context context, String token) {
        context.getSharedPreferences(INVITE_CLIPBOARD_PREFS, Context.MODE_PRIVATE).edit().putString(INVITE_CLIPBOARD_OFFERED, sha256(token)).apply();
    }

    private static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte item : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", item));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public void receiveInvitation(String raw) {
        // The invite page also copies this link; mark it offered so the clipboard check does not ask about it again.
        String token = com.stog.app.trip.InvitationInput.parse(raw);
        Context context = getContext();
        if (token != null && context != null) markInvitationOffered(context, token);
        pendingInvitationInput = raw;
        if (auth == null) return; // view not created yet: onViewCreated and the sign-in render pick it up
        if (!signedIn) auth.rememberInvitation(raw);
        if (signedIn && trips.prepareJoin(raw)) {
            pendingInvitationInput = null;
            openJoin();
        }
    }

    void showHome() {
        if (!signedIn) return;
        if (binding.productNavigation.getSelectedItemId() != R.id.destination_home) {
            binding.productNavigation.setSelectedItemId(R.id.destination_home);
        }
        showRoot(new HomeFragment(), "home");
    }

    /** An open record session is ended on the server first, so it never stays open after its local samples are discarded. */
    void logout() {
        com.stog.app.record.RecordSessionStore.Snapshot open = new com.stog.app.record.RecordSessionStore(requireContext()).snapshot();
        if (open == null) { auth.logout(); return; }
        AuthViewModel signedOut = auth;
        auth.api().json("POST", "/api/record-sessions/" + open.sessionId() + "/end", null, ignored -> signedOut.logout());
    }

    void openNotifications() {
        if (!(getChildFragmentManager().findFragmentById(R.id.trip_product_container) instanceof NotificationsFragment)) open(new NotificationsFragment());
    }

    /** The bell itself carries the unread dot, so it survives the toolbar rebuilding its action views on every navigation. */
    private void showUnread(Long count) {
        unreadCount = count == null ? 0 : count;
        refreshBell();
    }

    /**
     * The toolbar tints its icons to match the page (dark over a photo, light otherwise). A tint on the menu item would also paint the
     * unread dot, so only the bell layer is tinted here and the item itself carries no tint.
     */
    private void refreshBell() {
        if (binding == null) return;
        android.view.MenuItem bell = binding.productToolbar.getMenu().findItem(R.id.action_notifications);
        int ink = bellInk != null ? bellInk : MaterialColors.getColor(binding.getRoot(), com.google.android.material.R.attr.colorOnSurface);
        android.graphics.drawable.Drawable body = java.util.Objects.requireNonNull(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ashell_bell)).mutate();
        body.setTint(ink);
        boolean unread = unreadCount > 0;
        if (unread) {
            android.graphics.drawable.LayerDrawable withDot = (android.graphics.drawable.LayerDrawable)
                java.util.Objects.requireNonNull(androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.ashell_bell_unread)).mutate();
            withDot.setDrawable(0, body);
            body = withDot;
        }
        bell.setIcon(body);
        MenuItemCompat.setContentDescription(bell, unread ? getString(R.string.notifications_unread, (int) Math.min(unreadCount, 99)) : getString(R.string.notifications_title));
    }

    void openPlace(String placeId) {
        trips.startPlaceSearchWithoutTrip();
        trips.selectPlace(placeId);
        open(new PlaceDetailFragment());
    }

    public void openProfile(String userId) {
        com.stog.app.social.SocialViewModel.ProfileState me = social.profile(SocialViewModel.ME).getValue();
        if (me != null && me.profile() != null && me.profile().userId().equals(userId)) {
            binding.productNavigation.setSelectedItemId(R.id.destination_account);
            return;
        }
        open(AccountFragment.forUser(userId));
    }

    void openPostList(String feed, @Nullable String startPostId) { open(PostListFragment.create(feed, startPostId)); }
    void openPostCompose() { open(new PostComposeFragment()); }
    void openPhotoLocation(double latitude, double longitude) { open(PhotoLocationFragment.create(latitude, longitude)); }
    void openProfileEdit() { open(new ProfileEditFragment()); }
    void openBlockedUsers() { open(new BlockedUsersFragment()); }
    void openTrip(String tripId) { trips.select(tripId); open(new TripDetailFragment()); }
    /** After a place is saved, show that trip's basket in place of the search and detail screens that led there. */
    public void openTripBasket(String tripId) {
        getChildFragmentManager().popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
        openTrip(tripId);
    }
    void openImportJob(String jobId) { trips.openImportJob(jobId); social.markImportRead(jobId); open(new PlaceImportFragment()); }

    /**
     * The bell is refreshed on return, whenever a push arrives while the app is in front, and every {@link #UNREAD_POLL_MILLIS}
     * in case a push is missed: a link import finishes seconds after the share, and likes arrive while a screen stays open.
     */
    @Override public void onResume() {
        super.onResume();
        StogPushService.listenInApp(pushArrived);
        unreadPoll.removeCallbacks(pollUnread);
        pollUnread.run();
    }

    @Override public void onPause() {
        StogPushService.listenInApp(null);
        unreadPoll.removeCallbacks(pollUnread);
        super.onPause();
    }

    private void openHomePlaceSearch() {
        trips.startPlaceSearchWithoutTrip();
        open(new PlaceSearchFragment());
    }

    void openTripCreate() { open(new TripCreateFragment()); }
    /** Link import from home: no trip is chosen yet, so each saved place asks which trip it goes to. */
    void openPlaceImport() {
        trips.startPlaceSearchWithoutTrip();
        trips.receiveSharedText("");
        open(new PlaceImportFragment());
    }

    boolean openMyMap() {
        if (!signedIn || getChildFragmentManager().isStateSaved()
                || !(getChildFragmentManager().findFragmentById(R.id.trip_product_container) instanceof HomeFragment)) return false;
        open(new MyMapFragment());
        return true;
    }

    public void openSelectedTrip() {
        if (!signedIn) return;
        getChildFragmentManager().beginTransaction().setReorderingAllowed(true)
                .setCustomAnimations(R.anim.trip_card_forward, R.anim.trip_card_forward,
                        R.anim.trip_card_back, R.anim.trip_card_back)
                .replace(R.id.trip_product_container, new TripDetailFragment())
                .addToBackStack(null).commit();
    }

    private void socialLogin(String provider) {
        if (auth.hasProvider(provider)) auth.login(provider);
    }

    private android.widget.CompoundButton[] termsBoxes() {
        return new android.widget.CompoundButton[] {binding.termsAge, binding.termsService, binding.termsPrivacy, binding.termsLocation};
    }

    private void syncTerms() {
        boolean all = true;
        for (android.widget.CompoundButton box : termsBoxes()) all &= box.isChecked();
        binding.termsAll.setChecked(all);
        com.stog.app.auth.AccountViewModel.State state = account.state().getValue();
        binding.termsAgree.setEnabled(all && (state == null || !state.busy()));
    }

    private void renderTerms(com.stog.app.auth.AccountViewModel.State state) {
        boolean show = signedIn && state.status() != null && state.status().needsTerms();
        binding.termsConsent.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) syncTerms();
        if (show && state.message() != 0) {
            com.google.android.material.snackbar.Snackbar.make(binding.getRoot(), state.message(),
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show();
        }
    }

    private void openUrl(int url) {
        try {
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(getString(url))));
        } catch (android.content.ActivityNotFoundException missingBrowser) {
            com.google.android.material.snackbar.Snackbar.make(binding.getRoot(), R.string.auth_link_unavailable,
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show();
        }
    }

    private void selectLogin() {
        clearPasswords();
        clearSignupErrors();
        auth.showLogin();
    }

    private void selectSignup() {
        binding.authContent.requestFocus();
        clearPasswords();
        clearSignupErrors();
        auth.showSignup();
    }

    private void submit() {
        if (signupMode(auth.state().getValue())) {
            boolean valid = true;
            for (int index = 0; index < signupValidated.length; index++) {
                signupValidated[index] = true;
                valid &= validateSignupField(index);
            }
            if (!valid) return;
            auth.signup(value(binding.authUsername), value(binding.authDisplayName), value(binding.authRealName), value(binding.authPassword),
                    value(binding.authPasswordConfirm));
        } else {
            auth.login(value(binding.authUsername), value(binding.authPassword));
        }
        clearSignupErrors();
        clearPasswords();
    }

    private void watchSignupField(int index, android.widget.EditText field) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (!signupMode(auth.state().getValue())) return;
                signupEdited[index] = true;
                if (signupValidated[index]) validateSignupField(index);
                if (index == 1 && signupValidated[3]) validateSignupField(3);
            }
            @Override public void afterTextChanged(Editable text) { }
        });
        field.setOnFocusChangeListener((view, focused) -> {
            if (!focused && signupMode(auth.state().getValue()) && signupEdited[index]) {
                signupValidated[index] = true;
                validateSignupField(index);
            }
        });
    }

    private boolean validateSignupField(int index) {
        boolean valid;
        com.google.android.material.textfield.TextInputLayout layout;
        int hint;
        switch (index) {
            case 0 -> {
                valid = AuthViewModel.isValidUsername(AuthViewModel.canonicalUsername(value(binding.authUsername)));
                layout = binding.authUsernameLayout;
                hint = R.string.auth_username_helper;
            }
            case 1 -> {
                valid = AuthViewModel.isValidPassword(value(binding.authPassword));
                layout = binding.authPasswordLayout;
                hint = R.string.auth_password_helper;
            }
            case 2 -> {
                valid = AuthViewModel.isValidDisplayName(value(binding.authDisplayName));
                layout = binding.authDisplayNameLayout;
                hint = R.string.auth_display_name_error;
            }
            default -> {
                valid = !value(binding.authPasswordConfirm).isEmpty()
                        && value(binding.authPassword).equals(value(binding.authPasswordConfirm));
                layout = binding.authPasswordConfirmLayout;
                hint = R.string.auth_password_confirm_error;
            }
        }
        layout.setError(valid ? null : getString(hint));
        layout.setErrorEnabled(!valid);
        return valid;
    }

    private void clearSignupErrors() {
        java.util.Arrays.fill(signupEdited, false);
        java.util.Arrays.fill(signupValidated, false);
        binding.authUsernameLayout.setErrorEnabled(false);
        binding.authPasswordLayout.setErrorEnabled(false);
        binding.authDisplayNameLayout.setErrorEnabled(false);
        binding.authPasswordConfirmLayout.setErrorEnabled(false);
    }

    /** An update push was tapped: check now, or right after the session is restored when the app was not running. */
    void checkForUpdate() {
        if (signedIn) AppUpdate.check(requireActivity(), true); else updateTapped = true;
    }

    private void render(AuthStateMachine.State state) {
        boolean nowSignedIn = state.kind() == AuthStateMachine.Kind.SIGNED_IN;
        boolean welcome = false;
        if (account.markSignedIn(nowSignedIn)) {
            trips.clearEndedSession();
            social.resetSession();
            if (nowSignedIn) {
                account.load();
                welcome = social.api().takeWelcome();
                // updateToolbar() below asks for the unread count, and its first answer of the session also fills the notice list.
                StogPushService.register(requireContext());
                AppUpdate.check(requireActivity(), updateTapped);
                updateTapped = false;
                if (Build.VERSION.SDK_INT >= 33 && StogPushService.configured() && androidx.core.content.ContextCompat.checkSelfPermission(requireContext(),
                        android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS);
                }
            } else {
                account.clear();
            }
        }
        signedIn = nowSignedIn;
        updateToolbar();
        if (!nowSignedIn && state.kind() != AuthStateMachine.Kind.RESTORING) signedOutSeen = true;
        binding.authScroll.setVisibility(nowSignedIn ? View.GONE : View.VISIBLE);
        binding.signedInShell.setVisibility(nowSignedIn ? View.VISIBLE : View.GONE);
        if (nowSignedIn) {
            if (signedOutSeen || getChildFragmentManager().findFragmentById(R.id.trip_product_container) == null) showHome();
            signedOutSeen = false;
            // X-01: right after a social sign-up, check the names filled in from the provider once. It goes on top of home:
            // showHome clears the back stack, so opening it any earlier would be removed again.
            if (welcome) open(ProfileEditFragment.welcome());
            auth.rememberInvitation(null);
            if (pendingInvitationInput != null && trips.prepareJoin(pendingInvitationInput)) {
                pendingInvitationInput = null;
                openJoin();
            }
            if (pendingSharedText != null) openSharedLink();
            if (binding.getRoot().hasWindowFocus()) offerCopiedInvitation();
            return;
        }
        getChildFragmentManager().popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
        boolean signup = signupMode(state);
        binding.authDisplayNameLayout.setVisibility(signup ? View.VISIBLE : View.GONE);
        binding.authRealNameLayout.setVisibility(signup ? View.VISIBLE : View.GONE);
        binding.authPasswordConfirmLayout.setVisibility(signup ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams usernameParams = (LinearLayout.LayoutParams) binding.authUsernameLayout.getLayoutParams();
        usernameParams.topMargin = getResources().getDimensionPixelSize(
                signup ? R.dimen.space_medium : R.dimen.space_extra_large);
        binding.authUsernameLayout.setLayoutParams(usernameParams);
        if (!signup) clearSignupErrors();
        boolean submitting = state.kind() == AuthStateMachine.Kind.SUBMITTING_LOGIN
                || state.kind() == AuthStateMachine.Kind.SUBMITTING_SIGNUP || state.kind() == AuthStateMachine.Kind.RESTORING
                || state.kind() == AuthStateMachine.Kind.LOGGING_OUT || state.kind() == AuthStateMachine.Kind.LAUNCHING_LOGIN
                || state.kind() == AuthStateMachine.Kind.EXCHANGING || state.kind() == AuthStateMachine.Kind.CLEANING_UP_PROVIDER;
        binding.authProgress.setVisibility(submitting ? View.VISIBLE : View.GONE);
        binding.authSocialKakao.setEnabled(!submitting);
        binding.authSocialGoogle.setEnabled(!submitting);
        binding.authSocialNaver.setEnabled(!submitting);
        binding.authPrimaryAction.setEnabled(!submitting && state.kind() != AuthStateMachine.Kind.MISSING_CONFIGURATION);
        binding.authPrimaryAction.setText(signup ? R.string.auth_signup_action : R.string.auth_login_action);
        binding.authSwitchMode.setText(signup ? R.string.auth_signup_login_link : R.string.auth_signup_link);
        boolean kakao = auth.hasProvider("kakao"), naver = auth.hasProvider("naver"), google = auth.hasProvider("google");
        binding.authSocialKakao.setVisibility(kakao ? View.VISIBLE : View.GONE);
        binding.authSocialNaver.setVisibility(naver ? View.VISIBLE : View.GONE);
        binding.authSocialGoogle.setVisibility(google ? View.VISIBLE : View.GONE);
        binding.authSocial.setVisibility(!signup && (kakao || naver || google) ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams actionParams = (LinearLayout.LayoutParams) binding.authPrimaryAction.getLayoutParams();
        actionParams.topMargin = getResources().getDimensionPixelSize(
                signup ? R.dimen.space_large : R.dimen.space_extra_large);
        binding.authPrimaryAction.setLayoutParams(actionParams);
        binding.authTitle.setText(signup ? R.string.auth_signup_title : R.string.auth_login_title);
        androidx.core.widget.TextViewCompat.setTextAppearance(binding.authTitle,
                signup ? R.style.aform_title : com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
        binding.authTitle.setTextColor(com.google.android.material.color.MaterialColors.getColor(binding.authTitle,
                signup ? com.google.android.material.R.attr.colorOnSurface : com.google.android.material.R.attr.colorOnSurfaceVariant));
        LinearLayout.LayoutParams titleParams = (LinearLayout.LayoutParams) binding.authTitle.getLayoutParams();
        titleParams.topMargin = getResources().getDimensionPixelSize(
                signup ? R.dimen.space_medium : R.dimen.space_small);
        binding.authTitle.setLayoutParams(titleParams);
        ViewGroup.LayoutParams logoParams = binding.authLogo.getLayoutParams();
        logoParams.height = getResources().getDimensionPixelSize(
                signup ? R.dimen.signup_wordmark_height : R.dimen.auth_wordmark_height);
        binding.authLogo.setLayoutParams(logoParams);
        binding.authPassword.setImeOptions(signup ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE);
        int message = message(state);
        binding.authError.setText(message == 0 ? "" : getString(message));
        binding.authError.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
    }

    private int message(AuthStateMachine.State state) {
        if (state.kind() == AuthStateMachine.Kind.MISSING_CONFIGURATION) return R.string.auth_missing_configuration_body;
        if (state.kind() == AuthStateMachine.Kind.SIGNED_OUT_REVOKE_UNCONFIRMED) return R.string.auth_revoke_warning_body;
        if (state.kind() != AuthStateMachine.Kind.ERROR) return 0;
        String code = state.errorCode() == null ? "" : state.errorCode().replace(":signup", "").replace(":login", "");
        return switch (code) {
            case "PASSWORD_NOT_ACCEPTABLE" -> R.string.auth_password_not_acceptable;
            case "PROVIDER_LOGIN_FAILED" -> R.string.auth_provider_login_failed;
            case "AUTHENTICATION_REQUIRED" -> R.string.auth_invalid_credentials;
            case "ACCOUNT_NOT_CREATED" -> R.string.auth_account_not_created;
            case "AUTH_REGISTRATION_UNAVAILABLE" -> R.string.auth_registration_unavailable;
            case "DATABASE_BUSY", "DATABASE_OPERATION_FAILED", "NETWORK_ERROR" -> R.string.auth_retryable_error;
            default -> R.string.auth_invalid_input;
        };
    }

    private boolean signupMode(AuthStateMachine.State state) {
        if (state == null) return false;
        return state.kind() == AuthStateMachine.Kind.SIGNED_OUT_SIGNUP
                || state.kind() == AuthStateMachine.Kind.SUBMITTING_SIGNUP
                || (state.kind() == AuthStateMachine.Kind.ERROR && state.errorCode() != null && state.errorCode().endsWith(":signup"));
    }

    private void showRoot(Fragment fragment, String tag) {
        Fragment current = getChildFragmentManager().findFragmentById(R.id.trip_product_container);
        if (current != null && tag.equals(current.getTag())) return;
        getChildFragmentManager().popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
        FragmentTransaction swap = getChildFragmentManager().beginTransaction().setReorderingAllowed(true);
        if (current != null && motionEnabled(requireContext())) {
            swap.setCustomAnimations(R.animator.tab_fade_in, R.animator.tab_fade_out);
        }
        swap.replace(R.id.trip_product_container, fragment, tag).runOnCommit(this::updateToolbar).commit();
    }

    public static boolean motionEnabled(Context context) {
        boolean animators = Build.VERSION.SDK_INT >= 26 ? ValueAnimator.areAnimatorsEnabled()
                : Settings.Global.getFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        return animators && Settings.Global.getFloat(context.getContentResolver(), Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f;
    }

    private void open(Fragment fragment) {
        if (!signedIn) return;
        getChildFragmentManager().beginTransaction()
                .replace(R.id.trip_product_container, fragment)
                .addToBackStack(null)
                .commit();
    }

    private void openJoin() {
        if (!signedIn || getChildFragmentManager().findFragmentById(R.id.trip_product_container) instanceof TripJoinFragment) return;
        open(new TripJoinFragment());
    }

    private void clearPasswords() {
        binding.authPassword.setText(null);
        binding.authPasswordConfirm.setText(null);
    }

    private static String value(android.widget.EditText field) {
        return field.getText() == null ? "" : field.getText().toString();
    }

    @Override public void onDestroyView() {
        getChildFragmentManager().removeOnBackStackChangedListener(toolbarListener);
        binding.getRoot().getViewTreeObserver().removeOnPreDrawListener(chromeListener);
        binding.getRoot().getViewTreeObserver().removeOnWindowFocusChangeListener(clipboardListener);
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), null);
        binding.authSwitchMode.setOnClickListener(null);
        binding.authPrimaryAction.setOnClickListener(null);
        auth.detach();
        clearSignupErrors();
        pendingInvitationInput = null;
        binding = null;
        super.onDestroyView();
    }
}

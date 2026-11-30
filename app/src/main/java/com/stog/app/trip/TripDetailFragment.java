package com.stog.app.trip;

import java.util.List;
import java.util.ArrayList;

import androidx.core.content.ContextCompat;
import com.mapbox.maps.MapView;
import com.mapbox.geojson.Point;
import android.animation.Animator;
import android.animation.AnimatorSet;
import android.content.Intent;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import androidx.core.view.ViewCompat;
import com.google.android.material.color.MaterialColors;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.util.TypedValue;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.transition.MaterialSharedAxis;
import com.stog.app.AppWindowBars;
import com.stog.app.MainFragment;
import com.stog.app.BuildConfig;
import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentTripDetailBinding;
import com.stog.app.databinding.ItemTripRowBinding;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class TripDetailFragment extends Fragment {
    private MapView basketMap;
    private TripScheduleViewModel schedule;
    private java.io.Closeable tripEvents;
    private final android.os.Handler refreshHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refresh = () -> { if (this.model != null && this.model.selectedTripId() != null) { schedule.load(this.model.selectedTripId()); this.model.loadDetail(); } };
    private com.stog.app.record.RecordViewModel records;
    private final androidx.activity.result.ActivityResultLauncher<String[]> recordPermissions = registerForActivityResult(
        new androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(), granted -> { if (recordPermitted()) runPendingRecordAction(); else if (this.binding != null) this.binding.tripRecordStatus.setText(R.string.record_session_permission); });
    private Runnable pendingRecordAction;
    private FragmentTripDetailBinding binding;
    private TripViewModel model;
    private final ViewTreeObserver.OnScrollChangedListener basketSpacing = this::sizeBasket;
    private final ExecutorService coverWorker = Executors.newSingleThreadExecutor();
    private long imageGeneration;
    private long selectionGeneration;
    private Bitmap displayedCoverBitmap;
    private boolean coverSelectEnabled = true;
    private boolean coverUploadEnabled;
    private boolean coverRemoveEnabled;
    private android.app.Dialog moreDialog;
    private static volatile Uri debugPickerUri;
    private static volatile DebugPreparationHook debugPreparationHook;
    private final ActivityResultLauncher<String[]> picker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::selectedDocument);

    /** Instrumentation-only seam; release builds cannot consume an injected URI. */
    public interface DebugPreparationHook { void beforePreparation() throws Exception; void discarded(); }
    public static void installDebugPicker(Uri uri) { if (BuildConfig.DEBUG) debugPickerUri = uri; }
    public static void installDebugPreparationHook(DebugPreparationHook hook) { if (BuildConfig.DEBUG) debugPreparationHook = hook; }
    public static void clearDebugPicker() { debugPickerUri = null; debugPreparationHook = null; }

    // The transaction carries the direction, so other callers of this same detail never inherit it.
    public static Animator cardAnimator(Fragment fragment, boolean entering, int effect) {
        if (effect != R.anim.trip_card_forward && effect != R.anim.trip_card_back) return null;
        if (!MainFragment.motionEnabled(fragment.requireContext())) return new AnimatorSet();
        ViewGroup container = fragment.requireParentFragment().requireView().findViewById(R.id.trip_product_container);
        MaterialSharedAxis axis = new MaterialSharedAxis(MaterialSharedAxis.X, effect == R.anim.trip_card_forward);
        Animator animator = entering ? axis.onAppear(container, fragment.requireView(), null, null)
                : axis.onDisappear(container, fragment.requireView(), null, null);
        animator.setInterpolator(android.view.animation.AnimationUtils.loadInterpolator(fragment.requireContext(),
                android.R.interpolator.fast_out_slow_in));
        return animator.setDuration(220);
    }

    @Override public Animator onCreateAnimator(int transit, boolean enter, int nextAnim) {
        return cardAnimator(this, enter, nextAnim);
    }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) { binding = FragmentTripDetailBinding.inflate(inflater, container, false); return binding.getRoot(); }
    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        binding.getRoot().getViewTreeObserver().addOnScrollChangedListener(basketSpacing);
        binding.tripDetailRetry.setOnClickListener(ignored -> model.loadDetail()); binding.tripAddPlace.setOnClickListener(ignored -> open(new PlaceSearchFragment())); binding.tripDetailShare.setOnClickListener(ignored -> model.shareInvitation());
        bindRecordSession();
        schedule = new ViewModelProvider(requireParentFragment()).get(TripScheduleViewModel.class);
        schedule.state().observe(getViewLifecycleOwner(), this::renderSchedule);
        if (model.selectedTripId() != null) schedule.load(model.selectedTripId());
        model.detail().observe(getViewLifecycleOwner(), this::render); model.collaboration().observe(getViewLifecycleOwner(), this::renderCollaboration); model.cover().observe(getViewLifecycleOwner(), this::renderCover); model.members().observe(getViewLifecycleOwner(), ignored -> renderMeta()); model.loadDetail();
    }
    /** Header "more" menu: cover image, trip edit, and member management live here instead of on the page. */
    public void showMoreMenu() {
        if (binding == null || model == null) return;
        TripViewModel.DetailState state = model.detail().getValue();
        if (state == null || state.trip() == null) return;
        boolean admin = "ADMIN".equals(state.trip().role());
        List<CharSequence> labels = new ArrayList<>(); List<Runnable> actions = new ArrayList<>();
        if (coverSelectEnabled) { labels.add(getText(R.string.trip_cover_select)); actions.add(this::pickCover); }
        if (coverUploadEnabled) { labels.add(getText(R.string.trip_cover_upload)); actions.add(model::submitCover); }
        if (coverRemoveEnabled) { labels.add(getText(R.string.trip_cover_remove)); actions.add(() -> confirm(R.string.trip_confirm_cover_remove_title, model::removeCover)); }
        labels.add(getText(R.string.trip_edit_action)); actions.add(() -> open(new TripEditFragment()));
        if (admin) { labels.add(getText(R.string.trip_members_action)); actions.add(() -> open(new TripMembersFragment())); }
        if (admin) { labels.add(getText(R.string.trip_stop_share_action)); actions.add(model::stopInvitation); }
        if (admin) { labels.add(getText(R.string.trip_delete_action)); actions.add(() -> confirm(R.string.trip_confirm_delete_title, model::deleteTrip)); }
        else { labels.add(getText(R.string.trip_leave_action)); actions.add(() -> confirm(R.string.trip_confirm_leave_title, model::leaveTrip)); }
        if (moreDialog != null) moreDialog.dismiss();
        moreDialog = new MaterialAlertDialogBuilder(requireContext())
            .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> actions.get(which).run()).create();
        AppWindowBars.show(moreDialog);
    }
    private void pickCover() { long selection = ++selectionGeneration; Uri injected = BuildConfig.DEBUG ? debugPickerUri : null; if (injected != null) selectedDocument(injected, selection); else picker.launch(new String[]{"image/jpeg", "image/png"}); }
    private void selectedDocument(Uri uri) { selectedDocument(uri, selectionGeneration); }
    private void selectedDocument(Uri uri, long selection) {
        if (uri == null || !selectionCurrent(selection, model == null ? null : model.selectedTripId())) { if (binding != null) model.coverPermissionDenied(); return; }
        final String tripId = model.selectedTripId();
        ContentResolver resolver = requireContext().getApplicationContext().getContentResolver(); String type = resolver.getType(uri);
        if (!("image/jpeg".equals(type) || "image/png".equals(type))) { model.coverPermissionDenied(); return; }
        try { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (SecurityException ignored) { }
        android.content.Context appContext = requireContext().getApplicationContext(); android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        coverWorker.execute(() -> {
            try {
                DebugPreparationHook hook = BuildConfig.DEBUG ? debugPreparationHook : null; if (hook != null) hook.beforePreparation();
                CoverInput.Prepared prepared = CoverInput.copyAndPreview(resolver, uri, type, new File(appContext.getCacheDir(), "private-cover"));
                main.post(() -> { if (selectionCurrent(selection, tripId)) model.selectCover(prepared); else disposePrepared(prepared); });
            } catch (Exception exception) { main.post(() -> { if (selectionCurrent(selection, tripId)) model.coverPermissionDenied(); }); }
            finally { try { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (SecurityException ignored) { } }
        });
    }
    private boolean selectionCurrent(long selection, String tripId) { return binding != null && isAdded() && selection == selectionGeneration && tripId != null && tripId.equals(model.selectedTripId()); }
    private static void disposePrepared(CoverInput.Prepared prepared) { if (prepared.preview() != null && !prepared.preview().isRecycled()) prepared.preview().recycle(); prepared.file().delete(); DebugPreparationHook hook = BuildConfig.DEBUG ? debugPreparationHook : null; if (hook != null) hook.discarded(); }
    private void render(TripViewModel.DetailState state) {
        if (state.kind() == TripViewModel.DetailKind.IDLE && model.selectedTripId() == null) { requireParentFragment().getChildFragmentManager().popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE); return; }
        boolean loading = state.kind() == TripViewModel.DetailKind.LOADING; binding.tripDetailProgress.setVisibility(loading ? View.VISIBLE : View.GONE); binding.tripDetailRetry.setVisibility(state.kind() == TripViewModel.DetailKind.ERROR ? View.VISIBLE : View.GONE);
        binding.tripAddPlace.setVisibility(state.kind() == TripViewModel.DetailKind.CONTENT && state.trip() != null ? View.VISIBLE : View.GONE);
        if (state.trip() == null) { invalidateAndClearDisplayedCover(); binding.tripDetailName.setText(loading ? R.string.trip_detail_loading : R.string.trips_error); binding.tripDetailMeta.setText(""); binding.tripDetailStatus.setVisibility(View.GONE); notice(binding.tripBasketStatus, ""); binding.tripDetailShare.setVisibility(View.GONE); return; }
         AuthApiClient.Trip trip = state.trip(); binding.tripDetailName.setText(trip.name() == null ? getString(R.string.trip_title_missing) : trip.name());
        binding.tripDetailStatus.setVisibility(View.VISIBLE); binding.tripDetailStatus.setText(status(trip.status()));
        binding.tripDetailStatus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ContextCompat.getColor(requireContext(), !"UPCOMING".equals(trip.status()) && !"PAST".equals(trip.status()) ? R.color.stog_accent : R.color.stog_on_surface_variant)));
        TripViewModel.MembersState members = model.members().getValue();
        boolean membersCurrent = members != null && members.page() != null && trip.tripId().equals(members.page().tripId()) && members.page().planVersion() == trip.planVersion();
        if (!membersCurrent && (members == null || members.kind() != TripViewModel.MembersKind.LOADING)) model.loadMembers();
        renderMeta();
        renderBasket(state);
        renderSchedule(schedule.state().getValue());
        renderTripMap();
        boolean admin = "ADMIN".equals(trip.role()); binding.tripDetailShare.setVisibility(admin ? View.VISIBLE : View.GONE);
        loadDisplayCover(trip.cover());
    }
    private String status(String value) { return getString(switch (value) { case "UPCOMING" -> R.string.trip_status_upcoming; case "PAST" -> R.string.trip_status_past; default -> R.string.trip_status_ongoing; }); }
    /** Region, dates, and the members' names joined by middle dots; the member count stands in until the names load. */
    private void renderMeta() {
        if (binding == null) return;
        TripViewModel.DetailState state = model.detail().getValue();
        if (state == null || state.trip() == null) return;
        AuthApiClient.Trip trip = state.trip();
        String region = trip.regionLabel() == null ? getString(R.string.trip_region_missing) : trip.regionLabel();
        TripViewModel.MembersState members = model.members().getValue();
        String people = getString(R.string.trip_member_count, trip.memberCount());
        if (members != null && members.page() != null && trip.tripId().equals(members.page().tripId()) && !members.page().items().isEmpty()) {
            List<String> names = new ArrayList<>();
            for (AuthApiClient.Member member : members.page().items()) names.add(member.memberLabel() == null ? getString(R.string.trip_member_unnamed) : member.memberLabel());
            people = String.join(" · ", names);
            long rest = members.page().memberCount() - names.size();
            if (rest > 0) people += getString(R.string.trip_member_more, rest);
        }
        binding.tripDetailMeta.setText(getString(R.string.trip_detail_meta, region, trip.startDate(), trip.endDate(), people));
    }
    private void loadDisplayCover(AuthApiClient.Cover value) {
        final long request = ++imageGeneration; clearDisplayedCover();
        if (value == null) { notice(binding.tripCoverStatus, ""); coverRemoveEnabled = false; return; }
        notice(binding.tripCoverStatus, getText(R.string.trip_cover_loading)); coverRemoveEnabled = true;
        model.loadCoverImage(value, false, result -> {
            if (binding == null || request != imageGeneration) { if (result.bitmap() != null) result.bitmap().recycle(); return; }
            clearDisplayedCover();
            if (result.outcome() == AuthApiClient.CoverImageOutcome.CONTENT) { displayedCoverBitmap = result.bitmap(); binding.tripCoverImage.setImageBitmap(displayedCoverBitmap); binding.tripCoverImage.setVisibility(View.VISIBLE); notice(binding.tripCoverStatus, ""); }
            else notice(binding.tripCoverStatus, result.outcome() == AuthApiClient.CoverImageOutcome.MISSING ? "" : getText(R.string.trip_cover_error));
        });
    }
    private void renderCover(TripViewModel.CoverState state) {
        if (binding == null) return; boolean uploading = state.kind() == TripViewModel.CoverKind.UPLOADING; coverSelectEnabled = !uploading; coverUploadEnabled = state.kind() == TripViewModel.CoverKind.PREVIEW || state.kind() == TripViewModel.CoverKind.ERROR;
        if (state.preview() != null) { imageGeneration++; clearDisplayedCover(); binding.tripCoverImage.setImageBitmap(state.preview()); binding.tripCoverImage.setVisibility(View.VISIBLE); }
        else if (state.kind() == TripViewModel.CoverKind.MISSING || state.kind() == TripViewModel.CoverKind.AUTH_ENDED) invalidateAndClearDisplayedCover();
        int message = switch (state.kind()) { case PREVIEW -> R.string.trip_cover_preview; case UPLOADING -> R.string.trip_cover_uploading; case ERROR -> R.string.trip_cover_error; case PERMISSION_DENIED -> R.string.trip_cover_permission; case VERSION_CONFLICT -> R.string.trip_cover_conflict; default -> 0; }; if (message != 0) notice(binding.tripCoverStatus, getText(message));
    }
    private void invalidateAndClearDisplayedCover() { imageGeneration++; clearDisplayedCover(); }
    private void clearDisplayedCover() {
        if (binding != null) { binding.tripCoverImage.setImageDrawable(null); binding.tripCoverImage.setVisibility(View.GONE); }
        if (displayedCoverBitmap != null && !displayedCoverBitmap.isRecycled()) displayedCoverBitmap.recycle();
        displayedCoverBitmap = null;
    }
    private void renderCollaboration(TripViewModel.CollaborationState state) { notice(binding.tripDetailCollaborationStatus, switch (state.kind()) { case LOADING -> getString(R.string.trip_collaboration_loading); case RETRYABLE_ERROR -> getString(R.string.trip_collaboration_retryable); case VERSION_CONFLICT -> getString(R.string.trip_collaboration_conflict); case DATE_RANGE_CONFLICT -> getString(R.string.trip_collaboration_date_conflict); case ADMIN_REQUIRED -> getString(R.string.trip_collaboration_forbidden); case LAST_ADMIN_REQUIRED -> getString(R.string.trip_collaboration_last_admin); case INVITATION_UNUSABLE -> getString(R.string.trip_collaboration_invite_unusable); default -> ""; }); String inviteUri = model.consumePendingShareUri(); if (inviteUri != null) { shareInvitation(inviteUri); model.invitationShared(); } }
    private void confirm(int title, Runnable action) { AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(title).setMessage(R.string.trip_confirm_body).setNegativeButton(R.string.trip_confirm_cancel, null).setPositiveButton(R.string.trip_confirm_continue, (dialog, which) -> action.run()).create()); }
    private void bindRecordSession() {
        records = new ViewModelProvider(requireActivity()).get(com.stog.app.record.RecordViewModel.class);
        records.session().observe(getViewLifecycleOwner(), this::renderRecordSession);
        binding.tripRecordEnd.setOnClickListener(ignored -> records.endSession());
        binding.tripPostPhotos.setOnClickListener(ignored -> { String id = model.selectedTripId(); if (id != null) open(com.stog.app.PostComposeFragment.forTrip(id)); });
        records.loadSession();
    }

    private void renderRecordSession(com.stog.app.record.RecordViewModel.SessionState state) {
        if (binding == null) return;
        String tripId = model.selectedTripId();
        boolean mine = tripId != null && tripId.equals(state.tripId());
        boolean other = !mine && (state.kind() == com.stog.app.record.RecordViewModel.SessionKind.ACTIVE || state.kind() == com.stog.app.record.RecordViewModel.SessionKind.PAUSED);
        binding.tripRecordEnd.setVisibility(mine ? View.VISIBLE : View.GONE);
        binding.tripRecordPrimary.setEnabled(!other && state.kind() != com.stog.app.record.RecordViewModel.SessionKind.UNKNOWN);
        if (other) { binding.tripRecordStatus.setText(R.string.record_session_other_trip); binding.tripRecordPrimary.setText(R.string.record_session_start); binding.tripRecordPrimary.setOnClickListener(null); return; }
        switch (mine ? state.kind() : com.stog.app.record.RecordViewModel.SessionKind.NONE) {
            case ACTIVE -> { binding.tripRecordStatus.setText(R.string.record_session_active); binding.tripRecordPrimary.setText(R.string.record_session_pause); binding.tripRecordPrimary.setOnClickListener(ignored -> records.pauseSession()); }
            case PAUSED -> { binding.tripRecordStatus.setText(R.string.record_session_paused); binding.tripRecordPrimary.setText(R.string.record_session_resume); binding.tripRecordPrimary.setOnClickListener(ignored -> withRecordPermission(() -> records.resumeSession())); }
            default -> {
                binding.tripRecordStatus.setText(state.kind() == com.stog.app.record.RecordViewModel.SessionKind.ERROR ? R.string.record_session_error : R.string.record_session_idle);
                binding.tripRecordPrimary.setText(R.string.record_session_start);
                binding.tripRecordPrimary.setOnClickListener(ignored -> withRecordPermission(() -> { String id = model.selectedTripId(); if (id != null) records.startSession(id); }));
            }
        }
    }

    private boolean recordPermitted() {
        android.content.Context context = requireContext();
        boolean location = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean notifications = android.os.Build.VERSION.SDK_INT < 33 || androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        return location && notifications;
    }

    private void withRecordPermission(Runnable action) {
        if (recordPermitted()) { action.run(); return; }
        pendingRecordAction = action;
        recordPermissions.launch(android.os.Build.VERSION.SDK_INT >= 33
            ? new String[] {android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.POST_NOTIFICATIONS}
            : new String[] {android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION});
    }

    private void runPendingRecordAction() { Runnable action = pendingRecordAction; pendingRecordAction = null; if (action != null) action.run(); }

    @Override public void onStart() {
        super.onStart();
        String tripId = model == null ? null : model.selectedTripId();
        if (tripId != null) tripEvents = schedule.api().tripEvents(tripId, () -> { refreshHandler.removeCallbacks(refresh); refreshHandler.postDelayed(refresh, 300); });
    }

    @Override public void onStop() {
        refreshHandler.removeCallbacks(refresh);
        if (tripEvents != null) { try { tripEvents.close(); } catch (java.io.IOException ignored) { } tripEvents = null; }
        super.onStop();
    }

    private static void notice(TextView view, CharSequence message) {
        view.setText(message);
        view.setVisibility(message.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private int px(int dimension) { return getResources().getDimensionPixelSize(dimension); }

    // A2's spacious cover view becomes a denser basket as the sheet reaches the toolbar.
    private void sizeBasket() {
        if (binding == null) return;
        int header = px(R.dimen.adetail_basket_header);
        float fraction = Math.min(1f, Math.max(0, binding.getRoot().getScrollY()) /
            (float) Math.max(1, binding.aHeroSheet.getTop() - header));
        int headerHeight = Math.round(header + fraction * (px(R.dimen.adetail_basket_header_compact) - header));
        if (binding.adetailBasketHeader.getMinimumHeight() != headerHeight) binding.adetailBasketHeader.setMinimumHeight(headerHeight);
        int expanded = px(R.dimen.adetail_basket_row);
        int rowHeight = Math.round(expanded + fraction * (px(R.dimen.adetail_basket_row_compact) - expanded));
        int count = binding.tripBasketRows.getChildCount();
        for (int i = 0; i < count; i++) {
            View row = binding.tripBasketRows.getChildAt(i);
            int height = rowHeight - (i < count - 1 ? px(R.dimen.divider_thickness) : 0);
            if (row.getMinimumHeight() != height) row.setMinimumHeight(height);
        }
        ViewGroup.MarginLayoutParams map = (ViewGroup.MarginLayoutParams) binding.tripBasketMap.getLayoutParams();
        int gap = px(R.dimen.adetail_gap);
        int margin = Math.round(gap + fraction * (px(R.dimen.adetail_map_compact_gap) - gap));
        if (map.topMargin != margin) { map.topMargin = margin; binding.tripBasketMap.setLayoutParams(map); }
    }

    private void renderBasket(TripViewModel.DetailState state) {
        binding.tripBasketRows.removeAllViews();
        if (state.basket() == null) { notice(binding.tripBasketStatus, getText(R.string.trip_basket_error)); return; }
        notice(binding.tripBasketStatus, state.basket().items().isEmpty() ? getString(R.string.trip_basket_empty) : "");
        boolean editable = !"PAST".equals(state.trip().status());
        for (AuthApiClient.BasketItem item : state.basket().items()) {
            ItemTripRowBinding row = ItemTripRowBinding.inflate(getLayoutInflater(), binding.tripBasketRows, false);
            row.tripRowName.setText(item.placeName() == null ? getString(R.string.trip_basket_item) : item.placeName());
            row.tripRowName.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_place_24, 0, 0, 0);
            row.tripRowAction.setText(R.string.schedule_add);
            row.tripRowAction.setVisibility(editable ? View.VISIBLE : View.GONE);
            row.tripRowAction.setOnClickListener(ignored -> pickDay(item.tripItemId()));
            row.tripRowDelete.setVisibility(editable ? View.VISIBLE : View.GONE);
            row.tripRowDelete.setOnClickListener(ignored -> confirmDelete(item.tripItemId()));
            binding.tripBasketRows.addView(row.getRoot());
        }
        sizeBasket();
    }

    private List<java.time.LocalDate> tripDays() {
        TripViewModel.DetailState state = model.detail().getValue();
        List<java.time.LocalDate> days = new ArrayList<>();
        if (state == null || state.trip() == null) return days;
        try {
            java.time.LocalDate start = java.time.LocalDate.parse(state.trip().startDate()), end = java.time.LocalDate.parse(state.trip().endDate());
            for (java.time.LocalDate day = start; !day.isAfter(end) && days.size() < 60; day = day.plusDays(1)) days.add(day);
        } catch (java.time.format.DateTimeParseException ignored) { }
        return days;
    }

    private String dayLabel(int index, java.time.LocalDate day) {
        return getString(R.string.schedule_day, index + 1, day.format(java.time.format.DateTimeFormatter.ofPattern("M월 d일 (E)", java.util.Locale.KOREAN)));
    }

    private void pickDay(String tripItemId) {
        List<java.time.LocalDate> days = tripDays();
        TripScheduleViewModel.State state = schedule.state().getValue();
        if (days.isEmpty() || state.planVersion() < 0) return;
        String[] labels = new String[days.size()];
        for (int index = 0; index < days.size(); index++) labels[index] = dayLabel(index, days.get(index));
        AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.schedule_pick_day)
            .setItems(labels, (dialog, which) -> schedule.place(tripItemId, days.get(which).toString(), null, state.planVersion(), model::loadDetail)).create());
    }

    private void renderSchedule(TripScheduleViewModel.State state) {
        if (binding == null || state == null) return;
        binding.tripScheduleRows.removeAllViews();
        notice(binding.tripScheduleStatus, switch (state.notice()) {
            case CONFLICT -> getString(R.string.schedule_conflict);
            case FAILED -> getString(R.string.schedule_failed);
            case ALREADY_IN_BASKET -> getString(R.string.schedule_already_in_basket);
            case NONE -> state.kind() == TripScheduleViewModel.Kind.LOADING ? getString(R.string.schedule_loading)
                : state.kind() == TripScheduleViewModel.Kind.ERROR ? getString(R.string.schedule_error) : "";
        });
        if (state.kind() != TripScheduleViewModel.Kind.CONTENT) return;
        TripViewModel.DetailState detail = model.detail().getValue();
        boolean editable = detail != null && detail.trip() != null && !"PAST".equals(detail.trip().status()) && !state.busy();
        List<java.time.LocalDate> days = tripDays();
        for (int index = 0; index < days.size(); index++) {
            String date = days.get(index).toString();
            TextView header = (TextView) getLayoutInflater().inflate(R.layout.adetail_day, binding.tripScheduleRows, false);
            androidx.core.view.ViewCompat.setAccessibilityHeading(header, true);
            header.setText(dayLabel(index, days.get(index)));
            binding.tripScheduleRows.addView(header);
            List<TripScheduleViewModel.Item> items = new ArrayList<>();
            for (TripScheduleViewModel.Item item : state.items()) if (date.equals(item.date())) items.add(item);
            if (items.isEmpty()) {
                getLayoutInflater().inflate(R.layout.adetail_empty_day, binding.tripScheduleRows, true);
            }
            for (int position = 0; position < items.size(); position++) {
                TripScheduleViewModel.Item item = items.get(position);
                int target = position + 1;
                ItemTripRowBinding row = ItemTripRowBinding.inflate(getLayoutInflater(), binding.tripScheduleRows, false);
                String name = item.name() == null ? getString(R.string.trip_basket_item) : item.name();
                row.adetailTimeline.setVisibility(View.VISIBLE);
                row.adetailNumber.setText(String.valueOf(target));
                row.adetailLineUp.setVisibility(position > 0 ? View.VISIBLE : View.INVISIBLE);
                row.adetailLineDown.setVisibility(position + 1 < items.size() ? View.VISIBLE : View.INVISIBLE);
                row.tripRowName.setText(name);
                row.tripRowName.setContentDescription(getString(R.string.schedule_row, target, name));
                boolean movable = editable && items.size() > 1;
                row.tripRowDrag.setVisibility(movable ? View.VISIBLE : View.GONE);
                if (movable) enableDrag(row.getRoot(), row.tripRowDrag, position, items.size(), item.tripItemId(), date, state.planVersion());
                if (editable && position > 0) ViewCompat.addAccessibilityAction(row.getRoot(), getString(R.string.schedule_move_up),
                    (view, arguments) -> { schedule.place(item.tripItemId(), date, target - 1, state.planVersion(), model::loadDetail); return true; });
                if (editable && position < items.size() - 1) ViewCompat.addAccessibilityAction(row.getRoot(), getString(R.string.schedule_move_down),
                    (view, arguments) -> { schedule.place(item.tripItemId(), date, target + 1, state.planVersion(), model::loadDetail); return true; });
                row.tripRowDelete.setVisibility(editable ? View.VISIBLE : View.GONE);
                row.tripRowDelete.setOnClickListener(ignored -> confirmDelete(item.tripItemId()));
                row.tripRowAction.setText(R.string.schedule_to_basket);
                row.tripRowAction.setMinWidth(px(R.dimen.adetail_back_width));
                row.tripRowAction.setTextColor(header.getTextColors());
                row.tripRowAction.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.adetail_link_size));
                row.tripRowAction.setTypeface(row.tripRowName.getTypeface());
                row.tripRowAction.setVisibility(editable ? View.VISIBLE : View.GONE);
                row.tripRowAction.setOnClickListener(ignored -> schedule.place(item.tripItemId(), null, null, state.planVersion(), model::loadDetail));
                binding.tripScheduleRows.addView(row.getRoot());
            }
        }
        renderTripMap();
    }

    /** The handle lifts the row and follows the finger within its day; on release the row moves to the slot it was dropped over. */
    @SuppressLint("ClickableViewAccessibility")
    private void enableDrag(View row, View handle, int index, int count, String tripItemId, String date, long planVersion) {
        float[] start = new float[1];
        handle.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    start[0] = event.getRawY();
                    row.setElevation(getResources().getDimension(R.dimen.surface_elevation));
                    row.setBackgroundColor(MaterialColors.getColor(row, com.google.android.material.R.attr.colorSurfaceContainerHigh));
                }
                case MotionEvent.ACTION_MOVE -> {
                    float height = row.getHeight();
                    row.setTranslationY(Math.max(-index * height, Math.min((count - 1 - index) * height, event.getRawY() - start[0])));
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    int target = Math.max(0, Math.min(count - 1, index + Math.round(row.getTranslationY() / Math.max(1, row.getHeight()))));
                    row.setTranslationY(0);
                    row.setElevation(0);
                    row.setBackground(null);
                    view.getParent().requestDisallowInterceptTouchEvent(false);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP && target != index) schedule.place(tripItemId, date, target + 1, planVersion, model::loadDetail);
                }
                default -> { }
            }
            return true;
        });
    }

    private void confirmDelete(String tripItemId) {
        TripScheduleViewModel.State state = schedule.state().getValue();
        if (state == null || state.planVersion() < 0) return;
        AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.trip_item_delete_title).setMessage(R.string.trip_item_delete_body)
            .setNegativeButton(R.string.trip_confirm_cancel, null)
            .setPositiveButton(R.string.post_delete, (dialog, which) -> schedule.remove(tripItemId, state.planVersion(), model::loadDetail)).create());
    }

    private void shareInvitation(String inviteUri) {
        TripViewModel.DetailState detail = model.detail().getValue();
        String name = detail == null || detail.trip() == null || detail.trip().name() == null ? getString(R.string.trip_title_missing) : detail.trip().name();
        Intent chooser = Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.trip_invite_message, name, inviteUri)), getString(R.string.trip_share_chooser));
        if (android.os.Build.VERSION.SDK_INT >= 24)
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new android.content.ComponentName[] {new android.content.ComponentName(requireContext(), com.stog.app.ShareReceiverActivity.class)});
        startActivity(chooser);
    }

    private void renderTripMap() {
        if (binding == null) return;
        TripViewModel.DetailState detail = model.detail().getValue();
        List<AuthApiClient.BasketItem> items = detail == null || detail.basket() == null ? List.of() : detail.basket().items();
        List<StogMap.MapPlace> places = new ArrayList<>();
        TripScheduleViewModel.State planned = schedule == null ? null : schedule.state().getValue();
        List<java.time.LocalDate> days = tripDays();
        if (planned != null) for (TripScheduleViewModel.Item item : planned.items()) if (item.latitude() != null && item.longitude() != null) {
            int day = days.indexOf(java.time.LocalDate.parse(item.date())) + 1;
            places.add(new StogMap.MapPlace(item.placeId(), getString(R.string.schedule_map_label, day, item.name()), Point.fromLngLat(item.longitude(), item.latitude())));
        }
        for (AuthApiClient.BasketItem item : items) if (item.latitude() != null && item.longitude() != null) places.add(new StogMap.MapPlace(item.placeId(), item.placeName(), Point.fromLngLat(item.longitude(), item.latitude())));
        if (places.isEmpty()) { binding.tripBasketMap.setVisibility(View.GONE); return; }
        if (basketMap == null) basketMap = StogMap.attach(binding.tripBasketMap);
        if (basketMap == null) { binding.tripBasketMap.setVisibility(View.GONE); return; }
        binding.tripBasketMap.setVisibility(View.VISIBLE);
        StogMap.showPlaces(basketMap, places, placeId -> { model.selectPlace(placeId); open(new PlaceDetailFragment()); });
    }
    private void open(Fragment fragment) { requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, fragment).addToBackStack(null).commit(); }
    @Override public void onDestroyView() { binding.getRoot().getViewTreeObserver().removeOnScrollChangedListener(basketSpacing); binding.tripRecordPrimary.setOnClickListener(null); binding.tripRecordEnd.setOnClickListener(null); binding.tripPostPhotos.setOnClickListener(null); pendingRecordAction = null; binding.tripBasketMap.removeAllViews(); basketMap = null; invalidateAndClearDisplayedCover(); selectionGeneration++; binding.tripDetailRetry.setOnClickListener(null); binding.tripAddPlace.setOnClickListener(null); binding.tripDetailShare.setOnClickListener(null); if (moreDialog != null) moreDialog.dismiss(); moreDialog = null; binding = null; super.onDestroyView(); }
    @Override public void onDestroy() { coverWorker.shutdownNow(); super.onDestroy(); }
}

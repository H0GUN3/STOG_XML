package com.stog.app.trip;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.stog.app.AppWindowBars;
import com.stog.app.ListSheet;
import com.stog.app.MainFragment;
import com.stog.app.PostAdapter;
import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentTripMembersBinding;
import com.stog.app.databinding.ItemTripMemberBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

import java.util.List;

public final class TripMembersFragment extends Fragment {
    private FragmentTripMembersBinding binding;
    private TripViewModel model;
    private MemberAdapter adapter;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentTripMembersBinding.inflate(inflater, container, false); return binding.getRoot();
    }
    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        AuthApiClient api = new ViewModelProvider(requireActivity()).get(SocialViewModel.class).api();
        adapter = new MemberAdapter(api, member -> ((MainFragment) requireParentFragment()).openProfile(member.memberUserId()), this::showMenu);
        binding.tripMembersList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.tripMembersList.setAdapter(adapter);
        binding.tripMembersRetry.setOnClickListener(ignored -> model.loadMembers());
        model.members().observe(getViewLifecycleOwner(), this::render);
        model.loadMembers();
    }
    private void render(TripViewModel.MembersState state) {
        boolean loading = state.kind() == TripViewModel.MembersKind.LOADING;
        binding.tripMembersProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.tripMembersRetry.setVisibility(state.kind() == TripViewModel.MembersKind.ERROR ? View.VISIBLE : View.GONE);
        boolean admin = model.detail().getValue() != null && model.detail().getValue().trip() != null
            && "ADMIN".equals(model.detail().getValue().trip().role());
        adapter.submit(state.page() == null ? List.of() : state.page().items(), admin);
        binding.tripMembersStatus.setText(switch (state.kind()) {
            case LOADING -> getString(R.string.trip_members_loading); case EMPTY -> getString(R.string.trip_members_empty);
            case ERROR -> getString(R.string.trips_error); case AUTH_ENDED -> getString(R.string.trips_auth_ended); default -> "";
        });
        binding.tripMembersStatus.setVisibility(binding.tripMembersStatus.length() == 0 ? View.GONE : View.VISIBLE);
    }
    private void showMenu(AuthApiClient.Member member) {
        boolean promote = !"ADMIN".equals(member.role());
        CharSequence[] items = {getText(promote ? R.string.trip_member_make_admin : R.string.trip_member_make_member), getText(R.string.trip_member_remove)};
        ListSheet.show(this, 0, items, new int[] {R.drawable.ic_person_24, R.drawable.profile_logout}, which -> {
            if (which == 0) confirmRole(member, promote); else confirmRemove(member);
        });
    }
    private void confirmRole(AuthApiClient.Member member, boolean promote) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.trip_confirm_role_title)
            .setMessage(promote ? R.string.trip_member_make_admin_body : R.string.trip_member_make_member_body).setNegativeButton(R.string.trip_confirm_cancel, null)
            .setPositiveButton(R.string.trip_confirm_continue, (dialog, which) -> model.changeRole(member, promote ? "ADMIN" : "MEMBER")).create());
    }
    private void confirmRemove(AuthApiClient.Member member) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.trip_confirm_remove_title).setMessage(R.string.trip_confirm_body)
            .setNegativeButton(R.string.trip_confirm_cancel, null).setPositiveButton(R.string.trip_confirm_continue, (dialog, which) -> model.removeMember(member)).create());
    }
    @Override public void onDestroyView() {
        binding.tripMembersRetry.setOnClickListener(null); binding.tripMembersList.setAdapter(null); binding = null; super.onDestroyView();
    }

    private static final class MemberAdapter extends RecyclerView.Adapter<MemberHolder> {
        private final AuthApiClient api; private final Action open; private final Action menu; private List<AuthApiClient.Member> items = List.of(); private boolean admin;
        MemberAdapter(AuthApiClient api, Action open, Action menu) { this.api = api; this.open = open; this.menu = menu; setHasStableIds(true); }
        void submit(List<AuthApiClient.Member> next, boolean isAdmin) {
            int previous = items.size(); items = List.copyOf(next); admin = isAdmin;
            if (previous > 0) notifyItemRangeRemoved(0, previous);
            if (!items.isEmpty()) notifyItemRangeInserted(0, items.size());
        }
        @NonNull @Override public MemberHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) { return new MemberHolder(ItemTripMemberBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false)); }
        @Override public void onBindViewHolder(@NonNull MemberHolder holder, int position) { holder.bind(api, items.get(position), position, admin, open, menu); }
        @Override public int getItemCount() { return items.size(); }
        @Override public long getItemId(int position) { java.util.UUID id = java.util.UUID.fromString(items.get(position).memberUserId()); return id.getMostSignificantBits() ^ id.getLeastSignificantBits(); }
    }
    private static final class MemberHolder extends RecyclerView.ViewHolder {
        private final ItemTripMemberBinding binding;
        MemberHolder(ItemTripMemberBinding binding) { super(binding.getRoot()); this.binding = binding; }
        void bind(AuthApiClient api, AuthApiClient.Member member, int position, boolean admin, Action open, Action menu) {
            android.content.Context context = binding.getRoot().getContext();
            String name = member.self() ? context.getString(R.string.trip_member_you)
                : member.memberLabel() == null ? context.getString(R.string.trip_member_fallback, position + 1) : member.memberLabel();
            // Members carry no profile-image flag, so the image is requested for everyone; a 404 keeps the person icon.
            PostAdapter.bindAvatar(api, binding.tripMemberAvatar, new Social.User(member.memberUserId(), name, true));
            binding.tripMemberName.setText(name);
            binding.tripMemberRole.setText(roleLabel(context, member.role()));
            binding.tripMemberRow.setOnClickListener(view -> open.action(member));
            boolean manageable = admin && !member.self();
            binding.tripMemberMore.setVisibility(manageable ? View.VISIBLE : View.GONE);
            binding.tripMemberMore.setContentDescription(context.getString(R.string.trip_member_manage, name));
            binding.tripMemberMore.setOnClickListener(manageable ? view -> menu.action(member) : null);
        }
    }
    private static String roleLabel(android.content.Context context, String role) { return context.getString("ADMIN".equals(role) ? R.string.trip_role_admin : R.string.trip_role_member); }
    private interface Action { void action(AuthApiClient.Member member); }
}

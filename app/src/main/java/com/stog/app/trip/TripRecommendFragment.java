package com.stog.app.trip;

import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.stog.app.R;
import com.stog.app.databinding.FragmentTripRecommendBinding;
import com.stog.app.databinding.ItemRecommendMessageBinding;
import com.stog.app.databinding.ItemRecommendPlaceBinding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Chat with the AI about a trip; each answer lists up to five catalog places that can be put into the trip's basket. */
public final class TripRecommendFragment extends Fragment {
    private static final String ARG_TRIP_ID = "trip_id";

    private FragmentTripRecommendBinding binding;
    private TripRecommendViewModel chat;
    private TripViewModel trip;
    private Adapter adapter;

    public static TripRecommendFragment of(String tripId) {
        TripRecommendFragment fragment = new TripRecommendFragment();
        Bundle arguments = new Bundle(); arguments.putString(ARG_TRIP_ID, tripId); fragment.setArguments(arguments);
        return fragment;
    }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentTripRecommendBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        chat = new ViewModelProvider(this).get(TripRecommendViewModel.class);
        trip = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        adapter = new Adapter(new Actions() {
            @Override public void open(String placeId) {
                trip.selectPlace(placeId);
                requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, new PlaceDetailFragment()).addToBackStack(null).commit();
            }
            @Override public void save(String placeId) {
                TripRecommendViewModel.State now = chat.state().getValue();
                if (now != null && now.saving() != null) return;
                chat.saving(placeId);
                trip.saveImportedPlace(placeId);
            }
        });
        LinearLayoutManager layout = new LinearLayoutManager(requireContext());
        binding.recommendList.setLayoutManager(layout);
        binding.recommendList.setAdapter(adapter);
        binding.recommendSend.setOnClickListener(ignored -> send());
        binding.recommendInput.setOnEditorActionListener((field, action, event) -> { if (action == EditorInfo.IME_ACTION_SEND) { send(); return true; } return false; });
        for (String preset : getResources().getStringArray(R.array.recommend_presets)) {
            Chip chip = new Chip(requireContext());
            chip.setText(preset);
            chip.setEnsureMinTouchTargetSize(false);
            chip.setOnClickListener(ignored -> chat.send(requireArguments().getString(ARG_TRIP_ID), preset));
            binding.recommendPresets.addView(chip);
        }
        // The bottom clearance keeps the input above the raised camera tab; with the keyboard up that tab is gone, so the input sits on the keyboard.
        int clearance = getResources().getDimensionPixelSize(R.dimen.page_scroll_end_clearance);
        view.addOnLayoutChangeListener((changed, l, t, r, b, ol, ot, or, ob) -> {
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(changed);
            int bottom = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime()) ? 0 : clearance;
            if (changed.getPaddingBottom() != bottom) changed.post(() -> changed.setPadding(changed.getPaddingLeft(), changed.getPaddingTop(), changed.getPaddingRight(), bottom));
        });
        TripRecommendViewModel.State opened = chat.state().getValue();
        if (opened == null || opened.entries().isEmpty()) binding.recommendInput.post(() -> {
            if (binding == null) return;
            binding.recommendInput.requestFocus();
            androidx.core.view.WindowCompat.getInsetsController(requireActivity().getWindow(), binding.recommendInput).show(WindowInsetsCompat.Type.ime());
        });
        chat.state().observe(getViewLifecycleOwner(), this::render);
        trip.placeSave().observe(getViewLifecycleOwner(), this::onSave);
    }

    private void send() {
        CharSequence text = binding.recommendInput.getText();
        if (text == null || text.toString().isBlank()) return;
        chat.send(requireArguments().getString(ARG_TRIP_ID), text.toString());
        binding.recommendInput.setText(null);
    }

    private void render(TripRecommendViewModel.State state) {
        binding.recommendProgress.setVisibility(state.waiting() ? View.VISIBLE : View.GONE);
        binding.recommendSend.setEnabled(!state.waiting());
        int notice = switch (state.notice()) {
            case FAILED -> R.string.recommend_failed;
            case LIMIT -> R.string.recommend_limit;
            case NO_PLACES -> R.string.recommend_no_places;
            case UNAVAILABLE -> R.string.recommend_unavailable;
            case AUTH_ENDED -> R.string.trips_auth_ended;
            case NONE -> 0;
        };
        binding.recommendStatus.setVisibility(notice == 0 ? View.GONE : View.VISIBLE);
        if (notice != 0) binding.recommendStatus.setText(notice);
        int before = adapter.getItemCount();
        adapter.show(getResources().getStringArray(R.array.recommend_intro), state);
        if (adapter.getItemCount() > before) binding.recommendList.scrollToPosition(adapter.getItemCount() - 1);
    }

    /** Only the save this screen started is reported; an older result from another trip screen is ignored. */
    private void onSave(TripViewModel.PlaceSaveState save) {
        TripRecommendViewModel.State now = chat.state().getValue();
        String pending = now == null ? null : now.saving();
        if (pending == null || save == null) return;
        switch (save.kind()) {
            case SAVING -> { }
            case CREATED, ALREADY_EXISTS -> { chat.saved(pending); Toast.makeText(requireContext(), R.string.recommend_saved_toast, Toast.LENGTH_SHORT).show(); }
            default -> { chat.saving(null); Toast.makeText(requireContext(), R.string.recommend_save_failed, Toast.LENGTH_SHORT).show(); }
        }
    }

    @Override public void onDestroyView() {
        binding.recommendList.setAdapter(null);
        binding = null;
        adapter = null;
        super.onDestroyView();
    }

    private interface Actions { void open(String placeId); void save(String placeId); }
    /** A chat bubble (STOG's shows its avatar on the first of a run) or a recommended place card. */
    private record Row(@Nullable String text, boolean mine, boolean avatar, @Nullable TripRecommendViewModel.Place place, boolean saved, boolean saving) {}

    private static final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int MESSAGE = 0, PLACE = 1;
        private final Actions actions;
        private List<Row> rows = List.of();

        Adapter(Actions actions) { this.actions = actions; }

        void show(String[] intro, TripRecommendViewModel.State state) {
            List<Row> next = new ArrayList<>();
            for (int i = 0; i < intro.length; i++) next.add(new Row(intro[i], false, i == 0, null, false, false));
            for (TripRecommendViewModel.Entry entry : state.entries()) {
                if (!entry.text().isEmpty()) next.add(new Row(entry.text(), entry.mine(), !entry.mine(), null, false, false));
                for (TripRecommendViewModel.Place place : entry.places())
                    next.add(new Row(null, false, false, place, state.saved().contains(place.placeId()), place.placeId().equals(state.saving())));
            }
            rows = List.copyOf(next);
            notifyDataSetChanged();
        }

        @Override public int getItemCount() { return rows.size(); }
        @Override public int getItemViewType(int position) { return rows.get(position).place() == null ? MESSAGE : PLACE; }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            View view = type == MESSAGE ? ItemRecommendMessageBinding.inflate(inflater, parent, false).getRoot()
                : ItemRecommendPlaceBinding.inflate(inflater, parent, false).getRoot();
            return new RecyclerView.ViewHolder(view) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rows.get(position);
            if (row.place() == null) {
                ItemRecommendMessageBinding message = ItemRecommendMessageBinding.bind(holder.itemView);
                message.recommendMessage.setText(row.text());
                message.recommendMessage.setBackgroundResource(row.mine() ? R.drawable.recommend_bubble_mine : R.drawable.recommend_bubble_ai);
                message.recommendMessage.setTextColor(row.mine() ? ContextCompat.getColor(holder.itemView.getContext(), R.color.stog_on_banner)
                    : MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface));
                message.recommendAvatar.setVisibility(row.mine() ? View.GONE : row.avatar() ? View.VISIBLE : View.INVISIBLE);
                message.recommendMessageRow.setGravity(row.mine() ? Gravity.END : Gravity.START);
                return;
            }
            ItemRecommendPlaceBinding card = ItemRecommendPlaceBinding.bind(holder.itemView);
            TripRecommendViewModel.Place place = row.place();
            card.recommendPlaceName.setText(place.name());
            List<String> meta = new ArrayList<>();
            if (place.category() != null) meta.add(place.category());
            if (place.distanceMeters() != null) meta.add(place.distanceMeters() < 1000
                ? holder.itemView.getContext().getString(R.string.recommend_distance_m, place.distanceMeters())
                : String.format(Locale.ROOT, holder.itemView.getContext().getString(R.string.recommend_distance_km), place.distanceMeters() / 1000.0));
            if (place.regionLabel() != null) meta.add(place.regionLabel());
            card.recommendPlaceMeta.setText(String.join(" · ", meta));
            card.recommendPlaceReason.setText(place.reason());
            card.recommendPlaceReason.setVisibility(place.reason().isEmpty() ? View.GONE : View.VISIBLE);
            PlaceImageLoader.bind(card.recommendPlaceImage, place.imageUrl(), 256);
            card.recommendPlaceSave.setText(row.saved() ? R.string.recommend_saved : R.string.recommend_save);
            card.recommendPlaceSave.setEnabled(!row.saved() && !row.saving());
            card.recommendPlaceSave.setOnClickListener(ignored -> actions.save(place.placeId()));
            card.recommendPlaceRow.setOnClickListener(ignored -> actions.open(place.placeId()));
        }
    }
}

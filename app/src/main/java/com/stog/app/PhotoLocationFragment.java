package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.mapbox.maps.MapView;
import com.stog.app.databinding.FragmentPhotoLocationBinding;
import com.stog.app.trip.StogMap;

/** Where a post photo without a place was taken, as one marker on the map. */
public final class PhotoLocationFragment extends Fragment {
    private static final String ARG_LATITUDE = "latitude", ARG_LONGITUDE = "longitude";
    private FragmentPhotoLocationBinding binding;

    static PhotoLocationFragment create(double latitude, double longitude) {
        Bundle arguments = new Bundle();
        arguments.putDouble(ARG_LATITUDE, latitude);
        arguments.putDouble(ARG_LONGITUDE, longitude);
        PhotoLocationFragment fragment = new PhotoLocationFragment();
        fragment.setArguments(arguments);
        return fragment;
    }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPhotoLocationBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        MapView map = StogMap.attach(binding.photoLocationMap);
        if (map == null) { binding.photoLocationUnavailable.setVisibility(View.VISIBLE); return; }
        Bundle arguments = requireArguments();
        StogMap.showPoint(map, arguments.getDouble(ARG_LATITUDE), arguments.getDouble(ARG_LONGITUDE));
    }

    @Override public void onDestroyView() {
        binding.photoLocationMap.removeAllViews();
        binding = null;
        super.onDestroyView();
    }
}

package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.stog.app.databinding.FragmentMyMapBinding;
import com.stog.app.record.CellMapController;
import com.stog.app.record.RecordViewModel;

/** Full-screen map of my CELLs behind the floating navigation bar. */
public final class MyMapFragment extends Fragment {
    private FragmentMyMapBinding binding;
    private CellMapController map;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentMyMapBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        RecordViewModel records = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        map = new CellMapController(this, records, binding.myMapContainer, binding.myMapEmpty,
                getResources().getDimensionPixelSize(R.dimen.floating_nav_clearance));
    }

    @Override public void onDestroyView() {
        map.release();
        map = null;
        binding = null;
        super.onDestroyView();
    }
}

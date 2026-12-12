package com.stog.app.record;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Bundle;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationTokenSource;
import com.google.common.util.concurrent.ListenableFuture;
import com.stog.app.R;
import com.stog.app.databinding.FragmentRecordCameraBinding;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** STOG camera: the only place a photo can activate a CELL. The location is read at the moment of capture. */
public final class RecordCameraFragment extends Fragment {
    private static final int MAX_EDGE = 2048;
    private static final String[] PERMISSIONS = {Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};

    private FragmentRecordCameraBinding binding;
    private RecordViewModel model;
    private ImageCapture capture;
    /** The zoom a tap on the ratio label switches to from 1x, as the stock camera's preset does. */
    private static final float PRESET_ZOOM = 2f;
    private CancellationTokenSource locationCancel;
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissions);

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentRecordCameraBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        binding.cameraBack.setOnClickListener(ignored -> requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.cameraShutter.setOnClickListener(ignored -> shoot());
        binding.cameraPermissionAction.setOnClickListener(ignored -> permissions.launch(PERMISSIONS));
        if (granted()) startCamera(); else permissions.launch(PERMISSIONS);
    }

    private boolean granted() {
        Context context = requireContext();
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void onPermissions(Map<String, Boolean> result) {
        if (binding == null) return;
        if (granted()) startCamera(); else showPermission(true);
    }

    private void showPermission(boolean needed) {
        binding.cameraPermissionGroup.setVisibility(needed ? View.VISIBLE : View.GONE);
        binding.cameraShutter.setVisibility(needed ? View.GONE : View.VISIBLE);
    }

    private void startCamera() {
        showPermission(false);
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(requireContext());
        future.addListener(() -> {
            if (binding == null) return;
            try {
                ProcessCameraProvider provider = future.get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(binding.cameraPreview.getSurfaceProvider());
                capture = new ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(new ResolutionSelector.Builder().setResolutionStrategy(new ResolutionStrategy(new Size(1920, 1440),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build();
                provider.unbindAll();
                bindZoom(provider.bindToLifecycle(getViewLifecycleOwner(), CameraSelector.DEFAULT_BACK_CAMERA, preview, capture));
            } catch (Exception failure) {
                showStatus(R.string.record_capture_failed);
            }
        }, ContextCompat.getMainExecutor(requireContext()));
    }

    /** Pinch on the preview zooms within the lens's range, the label shows the ratio, and a tap on it toggles 1x and 2x. */
    private void bindZoom(androidx.camera.core.Camera bound) {
        androidx.camera.core.CameraControl control = bound.getCameraControl();
        androidx.lifecycle.LiveData<androidx.camera.core.ZoomState> zoom = bound.getCameraInfo().getZoomState();
        zoom.observe(getViewLifecycleOwner(), state -> {
            boolean zoomable = state.getMaxZoomRatio() > state.getMinZoomRatio();
            binding.cameraZoom.setVisibility(zoomable ? View.VISIBLE : View.GONE);
            binding.cameraZoom.setText(getString(R.string.record_zoom_ratio, state.getZoomRatio()));
        });
        android.view.ScaleGestureDetector pinch = new android.view.ScaleGestureDetector(requireContext(), new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(@NonNull android.view.ScaleGestureDetector detector) {
                androidx.camera.core.ZoomState state = zoom.getValue();
                if (state == null) return false;
                float ratio = Math.max(state.getMinZoomRatio(), Math.min(state.getMaxZoomRatio(), state.getZoomRatio() * detector.getScaleFactor()));
                control.setZoomRatio(ratio);
                return true;
            }
        });
        binding.cameraPreview.setOnTouchListener((preview, event) -> {
            pinch.onTouchEvent(event);
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) preview.performClick();
            return true;
        });
        binding.cameraZoom.setOnClickListener(ignored -> {
            androidx.camera.core.ZoomState state = zoom.getValue();
            if (state == null) return;
            control.setZoomRatio(state.getZoomRatio() > 1f ? 1f : Math.min(PRESET_ZOOM, state.getMaxZoomRatio()));
        });
    }

    private void shoot() {
        if (capture == null || binding == null) return;
        binding.cameraShutter.setEnabled(false);
        binding.cameraShutter.setAlpha(0.5f);
        showStatus(R.string.record_locating);
        File directory = new File(requireContext().getCacheDir(), "records");
        capture.takePicture(ContextCompat.getMainExecutor(requireContext()), new ImageCapture.OnImageCapturedCallback() {
            @Override public void onCaptureSuccess(@NonNull ImageProxy image) {
                int rotation = image.getImageInfo().getRotationDegrees();
                Bitmap bitmap = image.toBitmap();
                image.close();
                java.util.concurrent.Executor main = ContextCompat.getMainExecutor(requireContext().getApplicationContext());
                encoder.execute(() -> {
                    File photo = upright(bitmap, rotation, directory);
                    main.execute(() -> locate(photo));
                });
            }
            @Override public void onError(@NonNull ImageCaptureException failure) { fail(R.string.record_capture_failed); }
        });
    }

    private static File upright(Bitmap source, int rotation, File directory) {
        try {
            float scale = Math.min(1f, MAX_EDGE / (float) Math.max(source.getWidth(), source.getHeight()));
            Matrix matrix = new Matrix(); matrix.postRotate(rotation); matrix.postScale(scale, scale);
            Bitmap rotated = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
            if (!directory.isDirectory() && !directory.mkdirs()) return null;
            File file = new File(directory, "record-" + UUID.randomUUID() + ".jpg");
            try (FileOutputStream output = new FileOutputStream(file)) { rotated.compress(Bitmap.CompressFormat.JPEG, 85, output); }
            if (rotated != source) rotated.recycle();
            return file;
        } catch (IOException | RuntimeException failure) {
            return null;
        } finally {
            source.recycle();
        }
    }

    private void locate(File photo) {
        if (binding == null) { if (photo != null) photo.delete(); return; }
        if (photo == null) { fail(R.string.record_capture_failed); return; }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { photo.delete(); showPermission(true); return; }
        locationCancel = new CancellationTokenSource();
        LocationServices.getFusedLocationProviderClient(requireContext()).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, locationCancel.getToken())
            .addOnSuccessListener(location -> {
                if (binding == null) { photo.delete(); return; }
                if (location == null) { photo.delete(); fail(R.string.record_no_location); return; }
                model.captured(new RecordViewModel.Draft(photo, location.getLatitude(), location.getLongitude(),
                    location.hasAccuracy() ? (double) location.getAccuracy() : null, Instant.now().toString()));
                requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, new RecordComposeFragment()).addToBackStack(null).commit();
            })
            .addOnFailureListener(failure -> { photo.delete(); fail(R.string.record_no_location); });
    }

    private void fail(int message) {
        if (binding == null) return;
        showStatus(message);
        binding.cameraShutter.setEnabled(true);
        binding.cameraShutter.setAlpha(1f);
    }

    private void showStatus(int message) {
        binding.cameraStatus.setText(message);
        binding.cameraStatus.setVisibility(View.VISIBLE);
    }

    @Override public void onDestroyView() {
        if (locationCancel != null) locationCancel.cancel();
        binding.cameraBack.setOnClickListener(null);
        binding.cameraShutter.setOnClickListener(null); binding.cameraPermissionAction.setOnClickListener(null);
        binding.cameraPreview.setOnTouchListener(null); binding.cameraZoom.setOnClickListener(null);
        capture = null; binding = null; super.onDestroyView();
    }

    @Override public void onDestroy() { encoder.shutdown(); super.onDestroy(); }
}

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
    /** Preset ratios offered when the lens reaches them, like the stock camera; an ultra-wide minimum below 1x is offered too. */
    private static final float[] ZOOM_PRESETS = {1f, 2f, 3f, 10f};
    private final java.util.List<Float> zoomPresets = new java.util.ArrayList<>();
    /** Off by default; kept while this screen lives so a retake uses the same choice. */
    private boolean flashOn;
    /** The location arrived while the app was in the background; the compose screen opens once the user is back. */
    private boolean composePending;
    private static final String FLASH_ON = "flash_on", COMPOSE_PENDING = "compose_pending";
    private static final long FOCUS_RING_MS = 600;
    private CancellationTokenSource locationCancel;
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissions);

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentRecordCameraBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        if (state != null) { flashOn = state.getBoolean(FLASH_ON); composePending = state.getBoolean(COMPOSE_PENDING); }
        binding.cameraBack.setOnClickListener(ignored -> requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.cameraShutter.setOnClickListener(ignored -> shoot());
        binding.cameraFlash.setOnClickListener(ignored -> { flashOn = !flashOn; renderFlash(); });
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
                capture = new ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setFlashMode(flashMode())
                    .setResolutionSelector(new ResolutionSelector.Builder().setResolutionStrategy(new ResolutionStrategy(new Size(1920, 1440),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build();
                provider.unbindAll();
                androidx.camera.core.Camera bound = provider.bindToLifecycle(getViewLifecycleOwner(), CameraSelector.DEFAULT_BACK_CAMERA, preview, capture);
                bindZoom(bound);
                binding.cameraFlash.setVisibility(bound.getCameraInfo().hasFlashUnit() ? View.VISIBLE : View.GONE);
                renderFlash();
            } catch (Exception failure) {
                showStatus(R.string.record_capture_failed);
            }
        }, ContextCompat.getMainExecutor(requireContext()));
    }

    /** Pinch on the preview zooms within the lens's range; the preset row jumps to a ratio and marks the one in use. */
    private void bindZoom(androidx.camera.core.Camera bound) {
        androidx.camera.core.CameraControl control = bound.getCameraControl();
        androidx.lifecycle.LiveData<androidx.camera.core.ZoomState> zoom = bound.getCameraInfo().getZoomState();
        zoom.observe(getViewLifecycleOwner(), state -> {
            boolean zoomable = state.getMaxZoomRatio() > state.getMinZoomRatio();
            binding.cameraZoomPresets.setVisibility(zoomable ? View.VISIBLE : View.GONE);
            if (!zoomable) return;
            java.util.List<Float> presets = presetsFor(state.getMinZoomRatio(), state.getMaxZoomRatio());
            if (!presets.equals(zoomPresets)) buildZoomPresets(presets, control);
            renderZoomPresets(state.getZoomRatio());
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
        android.view.GestureDetector tap = new android.view.GestureDetector(requireContext(), new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(@NonNull android.view.MotionEvent event) {
                focus(control, event.getX(), event.getY());
                return true;
            }
        });
        binding.cameraPreview.setOnTouchListener((preview, event) -> {
            pinch.onTouchEvent(event);
            if (!pinch.isInProgress()) tap.onTouchEvent(event);
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) preview.performClick();
            return true;
        });
    }

    /** A tap focuses and meters there, as camera apps do; a ring marks the spot briefly. */
    private void focus(androidx.camera.core.CameraControl control, float x, float y) {
        androidx.camera.core.MeteringPoint point = binding.cameraPreview.getMeteringPointFactory().createPoint(x, y);
        control.startFocusAndMetering(new androidx.camera.core.FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS).build());
        View ring = binding.cameraFocusRing;
        ring.animate().cancel();
        ring.setX(x - ring.getWidth() / 2f); ring.setY(y - ring.getHeight() / 2f);
        ring.setAlpha(1f); ring.setScaleX(1.2f); ring.setScaleY(1.2f); ring.setVisibility(View.VISIBLE);
        ring.animate().scaleX(1f).scaleY(1f).setDuration(FOCUS_RING_MS / 3).withEndAction(() ->
            ring.animate().alpha(0f).setStartDelay(FOCUS_RING_MS).setDuration(FOCUS_RING_MS / 2)
                .withEndAction(() -> ring.setVisibility(View.INVISIBLE))).start();
    }

    private int flashMode() { return flashOn ? ImageCapture.FLASH_MODE_ON : ImageCapture.FLASH_MODE_OFF; }

    private void renderFlash() {
        if (capture != null) capture.setFlashMode(flashMode());
        binding.cameraFlash.setImageResource(flashOn ? R.drawable.record_flash_on : R.drawable.record_flash_off);
        binding.cameraFlash.setContentDescription(getString(flashOn ? R.string.record_flash_on : R.string.record_flash_off));
    }

    private static java.util.List<Float> presetsFor(float min, float max) {
        java.util.List<Float> presets = new java.util.ArrayList<>();
        if (min < 0.95f) presets.add(min);
        for (float preset : ZOOM_PRESETS) if (preset >= min - 0.01f && preset <= max + 0.01f) presets.add(preset);
        return presets;
    }

    private void buildZoomPresets(java.util.List<Float> presets, androidx.camera.core.CameraControl control) {
        zoomPresets.clear(); zoomPresets.addAll(presets);
        binding.cameraZoomPresets.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (float preset : presets) {
            View chip = inflater.inflate(R.layout.item_camera_zoom_preset, binding.cameraZoomPresets, false);
            chip.setContentDescription(getString(R.string.record_zoom_preset_description, zoomText(preset)));
            chip.setOnClickListener(ignored -> control.setZoomRatio(preset));
            binding.cameraZoomPresets.addView(chip);
        }
    }

    /** The highest preset at or below the ratio is filled and shows the exact ratio, as pinching lands between presets. */
    private void renderZoomPresets(float ratio) {
        int current = 0;
        for (int i = 0; i < zoomPresets.size(); i++) if (zoomPresets.get(i) <= ratio + 0.05f) current = i;
        for (int i = 0; i < zoomPresets.size(); i++) {
            android.widget.TextView chip = (android.widget.TextView) binding.cameraZoomPresets.getChildAt(i);
            chip.setSelected(i == current);
            chip.setText(i == current ? getString(R.string.record_zoom_label, zoomText(ratio)) : zoomText(zoomPresets.get(i)));
        }
    }

    /** 1 and 2 stay whole numbers, 0.6 and 1.4 keep one decimal. */
    private static String zoomText(float ratio) {
        float rounded = Math.round(ratio * 10f) / 10f;
        return rounded == Math.round(rounded) ? String.valueOf(Math.round(rounded)) : String.format(java.util.Locale.ROOT, "%.1f", rounded);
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
                openCompose();
            })
            .addOnFailureListener(failure -> { photo.delete(); fail(R.string.record_no_location); });
    }

    private void openCompose() {
        androidx.fragment.app.FragmentManager host = requireParentFragment().getChildFragmentManager();
        composePending = host.isStateSaved();
        if (composePending) return;
        host.beginTransaction().replace(R.id.trip_product_container, new RecordComposeFragment()).addToBackStack(null).commit();
    }

    @Override public void onResume() {
        super.onResume();
        if (composePending) openCompose();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(FLASH_ON, flashOn); out.putBoolean(COMPOSE_PENDING, composePending);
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
        binding.cameraBack.setOnClickListener(null); binding.cameraFlash.setOnClickListener(null);
        binding.cameraFocusRing.animate().cancel();
        binding.cameraShutter.setOnClickListener(null); binding.cameraPermissionAction.setOnClickListener(null);
        binding.cameraPreview.setOnTouchListener(null); binding.cameraZoomPresets.removeAllViews(); zoomPresets.clear();
        capture = null; binding = null; super.onDestroyView();
    }

    @Override public void onDestroy() { encoder.shutdown(); super.onDestroy(); }
}

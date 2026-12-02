package com.stog.app.record;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Sends stored session samples when the network is up; samples stay on the device until the server answers. */
public final class RecordUploadWorker extends Worker {
    private static final String NAME = "record-sample-upload";
    private static final int BATCH = 200;

    public RecordUploadWorker(@NonNull Context context, @NonNull WorkerParameters parameters) { super(context, parameters); }

    public static void enqueue(Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(RecordUploadWorker.class)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
    }

    /** Signed out: the location samples, the open session and pending uploads belong to the previous account and must not stay. */
    public static void discardAll(Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(NAME);
        RecordLocationService.stop(context);
        new RecordSessionStore(context).clear();
        RecordDatabase.get(context).samples().clear();
    }

    @NonNull @Override public Result doWork() {
        RecordSampleDao samples = RecordDatabase.get(getApplicationContext()).samples();
        AuthApiClient api = StogApplication.api(getApplicationContext());
        for (int round = 0; round < 20; round++) {
            List<RecordSample> pending = samples.pending(BATCH);
            if (pending.isEmpty()) return Result.success();
            Map<String, List<RecordSample>> bySession = new LinkedHashMap<>();
            for (RecordSample sample : pending) bySession.computeIfAbsent(sample.sessionId, ignored -> new ArrayList<>()).add(sample);
            for (Map.Entry<String, List<RecordSample>> entry : bySession.entrySet()) {
                AuthApiClient.JsonResult result;
                try { result = api.jsonBlocking("POST", "/api/record-sessions/" + entry.getKey() + "/samples", body(entry.getValue())); }
                catch (JSONException exception) { result = new AuthApiClient.JsonResult(AuthApiClient.JsonOutcome.REJECTED, 400, null, null); }
                switch (result.outcome()) {
                    case SUCCESS, REJECTED -> samples.delete(ids(entry.getValue()));
                    default -> { return Result.retry(); }
                }
            }
        }
        return Result.success();
    }

    private static JSONObject body(List<RecordSample> batch) throws JSONException {
        JSONArray array = new JSONArray();
        for (RecordSample sample : batch) array.put(new JSONObject().put("seq", sample.seq).put("latitude", sample.latitude).put("longitude", sample.longitude)
            .put("accuracy_m", sample.accuracyM).put("recorded_at", sample.recordedAt));
        return new JSONObject().put("samples", array);
    }

    private static List<Long> ids(List<RecordSample> batch) {
        List<Long> ids = new ArrayList<>();
        for (RecordSample sample : batch) ids.add(sample.id);
        return ids;
    }
}

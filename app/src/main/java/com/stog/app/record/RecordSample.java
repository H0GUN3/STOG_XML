package com.stog.app.record;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/** One measured location of a record session, kept on the device until the server has accepted it. */
@Entity(tableName = "record_sample", indices = {@Index(value = {"sessionId", "seq"}, unique = true)})
public class RecordSample {
    @PrimaryKey(autoGenerate = true) public long id;
    @NonNull public String sessionId = "";
    public int seq;
    public double latitude;
    public double longitude;
    public double accuracyM;
    @NonNull public String recordedAt = "";
}

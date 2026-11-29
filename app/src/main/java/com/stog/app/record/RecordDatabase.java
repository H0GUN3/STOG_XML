package com.stog.app.record;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

@Database(entities = {RecordSample.class}, version = 1, exportSchema = false)
public abstract class RecordDatabase extends RoomDatabase {
    private static volatile RecordDatabase instance;

    public abstract RecordSampleDao samples();

    public static RecordDatabase get(Context context) {
        if (instance == null) {
            synchronized (RecordDatabase.class) {
                if (instance == null) instance = Room.databaseBuilder(context.getApplicationContext(), RecordDatabase.class, "stog-record.db").build();
            }
        }
        return instance;
    }
}

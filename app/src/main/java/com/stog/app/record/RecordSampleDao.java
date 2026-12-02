package com.stog.app.record;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface RecordSampleDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) void insert(RecordSample sample);
    @Query("SELECT * FROM record_sample ORDER BY sessionId, seq LIMIT :limit") List<RecordSample> pending(int limit);
    @Query("DELETE FROM record_sample WHERE id IN (:ids)") void delete(List<Long> ids);
    @Query("SELECT count(*) FROM record_sample") int count();
    @Query("DELETE FROM record_sample") void clear();
}

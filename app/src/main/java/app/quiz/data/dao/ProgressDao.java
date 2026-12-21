package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.Upsert;
import app.quiz.data.entity.ProgressEntity;


@Dao
public interface ProgressDao {

    @Upsert
    void upsert(ProgressEntity progress);

    @Query("SELECT * FROM user_progress WHERE user_id = :userId LIMIT 1")
    ProgressEntity getById(String userId);

    @Query("DELETE FROM user_progress")
    void deleteAll();
}

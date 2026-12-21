package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.Upsert;

import java.util.List;

import app.quiz.data.entity.QuizSessionEntity;
import app.quiz.data.entity.QuizSessionResultEntity;

/** 答题会话 DAO：会话头（题库×模式×章节范围）+ 逐题结果。 */
@Dao
public interface QuizSessionDao {

    @Upsert
    void upsert(QuizSessionEntity entity);

    @Upsert
    void upsertResult(QuizSessionResultEntity entity);

    @Upsert
    void upsertResults(List<QuizSessionResultEntity> entities);

    @Query("SELECT * FROM quiz_sessions " +
            "WHERE bank_id = :bankId AND mode = :mode AND chapter_key = :chapterKey LIMIT 1")
    QuizSessionEntity get(String bankId, String mode, String chapterKey);

    @Query("SELECT * FROM quiz_session_results " +
            "WHERE bank_id = :bankId AND mode = :mode AND chapter_key = :chapterKey")
    List<QuizSessionResultEntity> getResults(String bankId, String mode, String chapterKey);

    @Query("UPDATE quiz_sessions SET current_index = :index " +
            "WHERE bank_id = :bankId AND mode = :mode AND chapter_key = :chapterKey")
    void updateIndex(String bankId, String mode, String chapterKey, int index);

    @Query("DELETE FROM quiz_sessions " +
            "WHERE bank_id = :bankId AND mode = :mode AND chapter_key = :chapterKey")
    void deleteSession(String bankId, String mode, String chapterKey);

    @Query("DELETE FROM quiz_session_results " +
            "WHERE bank_id = :bankId AND mode = :mode AND chapter_key = :chapterKey")
    void deleteResults(String bankId, String mode, String chapterKey);

    @Query("DELETE FROM quiz_sessions WHERE bank_id = :bankId")
    void deleteSessionsByBankId(String bankId);

    @Query("DELETE FROM quiz_session_results WHERE bank_id = :bankId")
    void deleteResultsByBankId(String bankId);

    @Query("DELETE FROM quiz_sessions")
    void deleteAllSessions();

    @Query("DELETE FROM quiz_session_results")
    void deleteAllResults();
}

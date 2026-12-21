package app.quiz.di;

import android.content.Context;

import com.google.gson.Gson;
import app.quiz.data.AppDatabase;
import app.quiz.data.BackupManager;
import app.quiz.data.ai.AiWeightEngine;
import app.quiz.data.repository.BackupRepository;
import app.quiz.data.repository.BankRepository;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.repository.ProgressRepository;
import app.quiz.data.repository.QuestionImageStore;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.repository.QuizRepository;
import app.quiz.data.repository.SemanticEmbeddingRepository;
import app.quiz.data.repository.HybridSearchRepository;

import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.android.qualifiers.ApplicationContext;
import dagger.hilt.components.SingletonComponent;

import javax.inject.Singleton;

/**
 * Hilt 数据层模块：提供 AppDatabase / Gson / 各 Repository 单例。
 *
 * 按领域拆分的 Repository：
 * - BankRepository：题库 CRUD + 指纹查重
 * - QuestionRepository：题目导入/查询/搜索
 * - ProgressRepository：进度读写
 * - BackupRepository：备份导入导出
 * - QuizRepository：答题核心 + UI 快照
 */
@Module
@InstallIn(SingletonComponent.class)
public final class DatabaseModule {

    @Singleton
    @Provides
    public AppDatabase provideAppDatabase(@ApplicationContext Context ctx) {
        return AppDatabase.getInstance(ctx);
    }

    @Singleton
    @Provides
    public Gson provideGson() {
        return new Gson();
    }

    @Singleton
    @Provides
    public QuestionImageStore provideQuestionImageStore(@ApplicationContext Context ctx) {
        return new QuestionImageStore(ctx);
    }

    @Singleton
    @Provides
    public JsonImporter provideJsonImporter(AppDatabase db, QuestionImageStore imageStore) {
        return new JsonImporter(db.questionDao(), imageStore);
    }

    @Singleton
    @Provides
    public BackupManager provideBackupManager(AppDatabase db, Gson gson,
            AiWeightEngine aiWeightEngine, SemanticEmbeddingRepository embeddingRepository) {
        return new BackupManager(
                gson,
                db.bankDao(), db.progressDao(),
                db.questionDao(), db.questionProgressDao(),
                db.quizSessionDao(), db, aiWeightEngine, embeddingRepository);
    }

    @Singleton
    @Provides
    public BankRepository provideBankRepository(AppDatabase db, JsonImporter importer,
            QuestionImageStore imageStore) {
        return new BankRepository(
                db.bankDao(), db.progressDao(),
                importer, db, imageStore);
    }

    @Singleton
    @Provides
    public SemanticEmbeddingRepository provideSemanticEmbeddingRepository(AppDatabase db,
            @ApplicationContext Context ctx) {
        return new SemanticEmbeddingRepository(db, ctx);
    }

    @Singleton
    @Provides
    public QuestionRepository provideQuestionRepository(AppDatabase db, JsonImporter importer,
            SemanticEmbeddingRepository embeddingRepository) {
        return new QuestionRepository(
                db.questionDao(), db.bankDao(), importer, db, embeddingRepository);
    }

    @Singleton
    @Provides
    public ProgressRepository provideProgressRepository(AppDatabase db, Gson gson) {
        return new ProgressRepository(
                db.progressDao(), db.questionProgressDao(), db.quizSessionDao(),
                db.questionDao(), db.bankDao(), gson, db);
    }

    @Singleton
    @Provides
    public BackupRepository provideBackupRepository(BackupManager backupManager,
            BankRepository bankRepository, QuestionRepository questionRepository) {
        return new BackupRepository(backupManager, bankRepository, questionRepository);
    }

    @Singleton
    @Provides
    public QuizRepository provideQuizRepository(AppDatabase db, AiWeightEngine aiWeightEngine,
            SemanticEmbeddingRepository embeddingRepository) {
        return new QuizRepository(
                db.bankDao(), db.questionDao(), db.progressDao(),
                db.questionProgressDao(), db.questionEmbeddingDao(), embeddingRepository,
                db, aiWeightEngine);
    }

    @Singleton
    @Provides
    public HybridSearchRepository provideHybridSearchRepository(QuestionRepository questionRepository) {
        return new HybridSearchRepository(questionRepository);
    }

}

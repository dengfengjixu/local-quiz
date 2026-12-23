package app.quiz;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import dagger.hilt.android.HiltAndroidApp;
import app.quiz.data.AppDatabase;
import app.quiz.data.repository.SemanticEmbeddingRepository;

import javax.inject.Inject;

/**
 * 应用入口：后台预初始化 Room 数据库，避免首次访问时阻塞 UI。
 */
@HiltAndroidApp
public class QuizApplication extends Application {
    private static final String TAG = "QuizApp";

    @Inject
    SemanticEmbeddingRepository embeddingRepository;

    @Override
    public void onCreate() {
        super.onCreate();

        app.quiz.common.InlineMarkdown.init(this);

        final Context appCtx = this;

        // 后台预热数据库：创建连接并触发 FTS5 表初始化
        new Thread(() -> {
            try {
                long t0 = System.currentTimeMillis();
                AppDatabase db = AppDatabase.getInstance(appCtx);
                // 轻量查询触发驱动 open 及建表/迁移回调
                db.bankDao().getById("__db_preinit__");
                long t1 = System.currentTimeMillis();
                Log.i(TAG, "[APP] db-preinit done in " + (t1 - t0) + "ms");

                // 补算缺失向量并刷新聚类；复习页不触发向量生成/聚类
                embeddingRepository.generateMissingAsync();
            } catch (Throwable t) {
                Log.e(TAG, "[APP] db-preinit FAILED", t);
            }
        }, "db-preinit").start();
    }
}

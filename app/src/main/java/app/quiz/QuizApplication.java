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

        // Markwon：题干 / 选项 / 解析 Markdown 渲染器
        app.quiz.common.InlineMarkdown.init(this);

        final Context appCtx = this;

        // 后台预热数据库（创建连接 + 触发 onCreate 建立 FTS5 表）
        new Thread(() -> {
            try {
                long t0 = System.currentTimeMillis();
                AppDatabase db = AppDatabase.getInstance(appCtx);
                // 通过轻量 DAO 查询触发驱动 open，以及 onCreate/onMigrate/onOpen 回调
                db.bankDao().getById("__db_preinit__");
                long t1 = System.currentTimeMillis();
                Log.i(TAG, "[APP] db-preinit done in " + (t1 - t0) + "ms");

                // 启动时补算缺失向量并立即刷新聚类；复习页面不会触发向量生成或聚类。
                embeddingRepository.generateMissingAsync();
            } catch (Throwable t) {
                Log.e(TAG, "[APP] db-preinit FAILED", t);
            }
        }, "db-preinit").start();
    }
}

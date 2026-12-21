package app.quiz.selftest;

import android.content.Context;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import app.quiz.data.AppDatabase;
import app.quiz.data.BackupManager;
import app.quiz.data.ai.AiWeightEngine;
import app.quiz.data.repository.BackupRepository;
import app.quiz.data.repository.BankRepository;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.repository.ProgressRepository;
import app.quiz.data.repository.QuestionImageStore;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.repository.SemanticEmbeddingRepository;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 设备端到端自测（androidTest）：marker 文件（files/run_self_test）触发，
 * 全链路构造数据层后执行 SelfTestService.runSelfSmokeTest，报告写 files/self_test_report.json。
 * 仅在 instrumentation 测试中调用，不再进入应用启动流程。
 */
public final class SelfTestRunner {

    private static final String TAG = "SelfTest";
    static final String MARKER_FILE = "run_self_test";
    static final String REPORT_FILE = "self_test_report.json";

    private SelfTestRunner() {
    }

    public static void runIfMarkerPresent(Context appCtx) {
        if (appCtx == null)
            return;
        File marker = new File(appCtx.getFilesDir(), MARKER_FILE);
        if (!marker.exists())
            return;
        // noinspection ResultOfMethodCallIgnored
        marker.delete();

        long t0 = System.currentTimeMillis();
        try {
            Gson gson = new Gson();
            AppDatabase db = AppDatabase.getInstance(appCtx);
            QuestionImageStore imageStore = new QuestionImageStore(appCtx);
            JsonImporter importer = new JsonImporter(db.questionDao(), imageStore);
            SemanticEmbeddingRepository embeddingRepo =
                    new SemanticEmbeddingRepository(db, appCtx);
            BackupManager bm = new BackupManager(gson, db.bankDao(), db.progressDao(),
                    db.questionDao(), db.questionProgressDao(), db.quizSessionDao(), db,
                    new AiWeightEngine(appCtx), embeddingRepo);

            BankRepository bankRepo = new BankRepository(db.bankDao(), db.progressDao(),
                    importer, db, imageStore);
            QuestionRepository questionRepo = new QuestionRepository(
                    db.questionDao(), db.bankDao(), importer, db, embeddingRepo);
            ProgressRepository progressRepo = new ProgressRepository(db.progressDao(),
                    db.questionProgressDao(), db.quizSessionDao(), db.questionDao(),
                    db.bankDao(), gson, db);
            BackupRepository backupRepo = new BackupRepository(bm, bankRepo, questionRepo);

            SelfTestService service = new SelfTestService(bankRepo, questionRepo,
                    progressRepo, backupRepo, db.bankDao(), db.questionDao(),
                    db.progressDao(), db.questionProgressDao(), db.quizSessionDao(), importer);

            String resultJson = service.runSelfSmokeTest();
            JsonObject result = gson.fromJson(resultJson, JsonObject.class);
            result.addProperty("durationMs", System.currentTimeMillis() - t0);
            write(appCtx, result.toString());
            Log.i(TAG, "[SelfTest] passed in " + (System.currentTimeMillis() - t0) + "ms");
        } catch (Throwable t) {
            Log.e(TAG, "[SelfTest] FAILED with exception", t);
            try {
                JsonObject err = new JsonObject();
                err.addProperty("passed", false);
                err.addProperty("exception", t.getClass().getName() + ": " + t.getMessage());
                err.addProperty("durationMs", System.currentTimeMillis() - t0);
                write(appCtx, err.toString());
            } catch (Throwable ignored) {
            }
        }
    }

    private static void write(Context ctx, String json) {
        try (FileOutputStream fos = ctx.openFileOutput(REPORT_FILE, Context.MODE_PRIVATE)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }
}

package app.quiz.home;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import app.quiz.R;
import app.quiz.data.BackupManager;
import app.quiz.data.repository.BackupRepository;
import app.quiz.data.repository.BankRepository;
import app.quiz.data.repository.ProgressRepository;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.repository.QuizRepository;
import app.quiz.data.repository.SemanticEmbeddingRepository;
import app.quiz.data.util.ZipQuestionPackage;
import app.quiz.di.DiskIO;
import app.quiz.model.UiState;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executor;

import javax.inject.Inject;

import dagger.hilt.android.lifecycle.HiltViewModel;
import dagger.hilt.android.qualifiers.ApplicationContext;

/**
 * 首页 ViewModel：UI 快照加载 + 题库切换 + 导入/导出编排。
 * <p>
 * 主要职责：
 * <ul>
 * <li>加载首页题库与进度快照 → {@link #load()}</li>
 * <li>切换题库 → {@link #switchBank(String)}（轻量 activeBankId 更新）</li>
 * <li>题库导入 → {@link #onQuestionBankImportPicked(Uri)}（原始题库 ZIP）</li>
 * <li>进度导入 → {@link #onProgressImportPicked(Uri)}（单题库进度备份 JSON）</li>
 * <li>覆盖恢复确认 → {@link #confirmRestore()}</li>
 * <li>进度导出 → {@link #onExportTargetPicked(Uri)}（SAF 导出）</li>
 * </ul>
 * 所有磁盘操作运行在单线程 IO Executor；结果经 LiveData 回到主线程。
 */
@HiltViewModel
public class HomeViewModel extends ViewModel {

    private static final String TAG = "HomeViewModel";

    private final QuizRepository quizRepository;
    private final BankRepository bankRepository;
    private final QuestionRepository questionRepository;
    private final ProgressRepository progressRepository;
    private final BackupRepository backupRepository;
    private final SemanticEmbeddingRepository embeddingRepository;
    private final Executor diskIO;
    private final Context appContext;

    // ===== 状态 =====
    private final MutableLiveData<UiState> snapshot = new MutableLiveData<>();
    /** 当前题库的章节卡片（随快照一起刷新） */
    private final MutableLiveData<List<app.quiz.model.ChapterUi>> chapters =
            new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Event<String>> toastEvent = new MutableLiveData<>();
    /** 长错误详情：用对话框完整展示，避免 Toast 截断后看不到具体文件名 / 路径。 */
    private final MutableLiveData<Event<String>> errorDialogEvent = new MutableLiveData<>();
    private final MutableLiveData<RestoreSummary> pendingRestore = new MutableLiveData<>();
    /** 导入/恢复执行阶段提示文案；null 或空表示撤下提示框 */
    private final MutableLiveData<String> importBusy = new MutableLiveData<>(null);
    /** 当前题库已持久化的语义聚类统计（题数 / 已聚类 / 簇数） */
    private final MutableLiveData<SemanticEmbeddingRepository.BankClusterStats> clusterStats =
            new MutableLiveData<>();


    /** 导入/导出重入守卫（仅进程内使用，无需驱动 UI） */
    private volatile boolean importing;
    private volatile boolean exporting;
    /** 快照加载守卫：volatile 保证多线程 happens-before */
    private volatile boolean loadingFlag;
    /**
     * 切换题库时的同步镜像：在主线程 switchBank() 立即写入，
     * HomeFragment 跳转答题/背题前优先读此字段，避免 LiveData postValue
     * 异步刷新导致的「用旧 activeBank 启动新页面」竞态。
     */
    private volatile String pendingActiveBankId;

    public LiveData<UiState> getSnapshot() {
        return snapshot;
    }

    public LiveData<List<app.quiz.model.ChapterUi>> getChapters() {
        return chapters;
    }

    public LiveData<Event<String>> getToastEvent() {
        return toastEvent;
    }

    public LiveData<Event<String>> getErrorDialogEvent() {
        return errorDialogEvent;
    }

    public LiveData<RestoreSummary> getPendingRestore() {
        return pendingRestore;
    }

    public LiveData<String> getImportBusy() {
        return importBusy;
    }

    public LiveData<SemanticEmbeddingRepository.BankClusterStats> getClusterStats() {
        return clusterStats;
    }

    public LiveData<SemanticEmbeddingRepository.ClusterProgress> getClusterProgress() {
        return embeddingRepository.getClusterProgress();
    }

    @Inject
    public HomeViewModel(QuizRepository quizRepository, BankRepository bankRepository,
            QuestionRepository questionRepository, ProgressRepository progressRepository,
            BackupRepository backupRepository,
            SemanticEmbeddingRepository embeddingRepository,
            @DiskIO Executor diskIO, @ApplicationContext Context appContext) {
        this.quizRepository = quizRepository;
        this.bankRepository = bankRepository;
        this.questionRepository = questionRepository;
        this.progressRepository = progressRepository;
        this.backupRepository = backupRepository;
        this.embeddingRepository = embeddingRepository;
        this.diskIO = diskIO;
        this.appContext = appContext;
    }

    // ===== 快照加载 =====

    /**
     * 首次进入 / data-changed 时调用：幂等（加载中跳过）。
     */
    public void load() {
        if (loadingFlag) {
            return;
        }
        reloadSnapshot();
    }

    /** 强制重载（切库 / 导入后），不受加载中守卫限制 */
    private void reloadSnapshot() {
        if (loadingFlag) {
            return;
        }
        loadingFlag = true;
        diskIO.execute(() -> {
            try {
                UiState parsed = quizRepository.getUiStateSnapshot();
                snapshot.postValue(parsed);
                List<app.quiz.model.ChapterUi> chapterList = new ArrayList<>();
                String activeBankId = resolveActiveBankId(parsed);
                if (!activeBankId.isEmpty()) {
                    chapterList = questionRepository.loadChapters(activeBankId,
                            progressRepository.getSequentialDoneIds(activeBankId),
                            new HashSet<>(progressRepository.getWrongQuestionIds(activeBankId)));
                }
                chapters.postValue(chapterList);
                clusterStats.postValue(activeBankId.isEmpty() ? null
                        : embeddingRepository.getClusterStats(activeBankId));
            } catch (Throwable t) {
                postToast(appContext.getString(R.string.load_failed_format, msg(t)));
            } finally {
                loadingFlag = false;
            }
        });
    }

    // ===== 题库切换 =====

    /** 轻量切库：只写 activeBankId，随后强制刷新快照（chips 高亮 + 卡片进度即时更新） */
    public void switchBank(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return;
        }
        // 同步镜像：主线程立即可读，避免切库后立刻点「随机练习」仍传旧 bankId
        pendingActiveBankId = bankId;
        diskIO.execute(() -> {
            try {
                progressRepository.setActiveBankId(bankId);
            } catch (Throwable t) {
                postToast(appContext.getString(R.string.switch_failed_format, msg(t)));
                return;
            }
            reloadSnapshot();
        });
    }

    /** 取最近一次 switchBank 的目标；用于 HomeFragment 跳转前优先使用最新 bankId */
    public String getPendingActiveBankId() {
        return pendingActiveBankId;
    }

    // ===== 题库管理 =====

    /** 删除题库：连同其题目与学习进度一并删除（切到题库管理与首页 UI 一致） */
    public void deleteBank(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return;
        }
        diskIO.execute(() -> {
            try {
                bankRepository.deleteBank(bankId);
                // 镜像可能仍指向被删题库，清空让跳转回退到快照中的新 activeBankId
                pendingActiveBankId = null;
                reloadSnapshot();
                postToast(appContext.getString(R.string.bank_deleted));
            } catch (Throwable t) {
                postToast(appContext.getString(R.string.delete_failed_format, msg(t)));
            }
        });
    }

    /** 重置题库学习进度（保留题库与题目，仅清空进度） */
    public void resetBank(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return;
        }
        diskIO.execute(() -> {
            try {
                progressRepository.clearProgressByBank(bankId);
                pendingActiveBankId = null;
                reloadSnapshot();
                postToast(appContext.getString(R.string.progress_reset));
            } catch (Throwable t) {
                postToast(appContext.getString(R.string.reset_failed_format, msg(t)));
            }
        });
    }

    // ===== 导入题库 =====

    /** 导入题库入口：只接受原始题库 ZIP；进度备份请使用「导入进度」。 */
    public void onQuestionBankImportPicked(Uri uri) {
        if (uri == null || importing) {
            return;
        }
        importing = true;
        importBusy.postValue(appContext.getString(R.string.import_parsing_bank));
        diskIO.execute(() -> {
            try {
                if (queryDisplayName(uri).matches("(?i).*\\.json$")) {
                    throw new IllegalArgumentException(
                            appContext.getString(R.string.import_bank_is_backup));
                }
                byte[] bytes = readZipFromUri(uri);
                BackupRepository.BankPackageData data = backupRepository.decodeBankPackage(bytes);
                // 题库名只取 manifest.json 的 name，解析阶段已拒绝缺失或空 name 的包
                String base = data.imagePackage.manifest.name;
                if (base.length() > 30)
                    base = base.substring(0, 30);
                importBankPackage(data, base);
            } catch (Throwable t) {
                Log.e(TAG, "导入题库失败", t);
                postErrorDialog(appContext.getString(R.string.import_bank_failed_format, msg(t)));
            } finally {
                importing = false;
                importBusy.postValue(null);
            }
        });
    }

    // ===== 导入进度 =====

    /** 导入进度入口：只接受单个进度备份 JSON；题库包请使用「导入题库」。 */
    public void onProgressImportPicked(Uri uri) {
        if (uri == null || importing) {
            return;
        }
        importing = true;
        importBusy.postValue(appContext.getString(R.string.import_reading_backup));
        diskIO.execute(() -> {
            try {
                byte[] bytes = readBackupJsonFromUri(uri);
                // 进入恢复确认弹窗前先撤下解析提示
                importBusy.postValue(null);
                importFullBackup(bytes);
            } catch (Throwable t) {
                Log.e(TAG, "导入进度失败", t);
                postErrorDialog(appContext.getString(R.string.import_progress_failed_format, msg(t)));
            } finally {
                importing = false;
                importBusy.postValue(null);
            }
        });
    }

    /** 进度备份只接受 .json，且必须是明文 JSON、不能是 ZIP 题库包。 */
    private byte[] readBackupJsonFromUri(Uri uri) throws IOException {
        byte[] bytes = readBytesFromUri(uri);
        if (bytes.length == 0)
            throw new IllegalArgumentException(appContext.getString(R.string.import_unreadable_file));
        String fileName = queryDisplayName(uri);
        if (!fileName.isEmpty() && !fileName.matches("(?i).*\\.json$"))
            throw new IllegalArgumentException(appContext.getString(R.string.import_json_only));
        if (ZipQuestionPackage.isZipHeader(bytes))
            throw new IllegalArgumentException(appContext.getString(R.string.import_progress_is_bank));
        return bytes;
    }

    /** 读取并校验导入 ZIP：扩展名与文件头。 */
    private byte[] readZipFromUri(Uri uri) throws IOException {
        byte[] bytes = readBytesFromUri(uri);
        if (bytes.length == 0)
            throw new IllegalArgumentException(appContext.getString(R.string.import_unreadable_file));
        String fileName = queryDisplayName(uri);
        if (!fileName.matches("(?i).*\\.zip$"))
            throw new IllegalArgumentException(appContext.getString(R.string.import_zip_only));
        if (!ZipQuestionPackage.isZipHeader(bytes))
            throw new IllegalArgumentException(appContext.getString(R.string.import_invalid_zip));
        return bytes;
    }

    /** 单题库包导入：按 manifest uuid（旧包用内容指纹）自动新建或合并。 */
    private void importBankPackage(BackupRepository.BankPackageData data, String suggestedName)
            throws Exception {
        importBusy.postValue(appContext.getString(R.string.import_loading_questions));
        BackupRepository.ImportResult result = backupRepository
                .importOrMergeBankPackage(data, suggestedName);
        progressRepository.setActiveBankId(result.bank.bankId);
        reloadSnapshot();
        if (result.created) {
            postToast(appContext.getString(R.string.import_bank_created_format,
                    result.bank.name, result.bank.questionCount));
        } else {
            postToast(appContext.getString(R.string.import_bank_merged_format,
                    result.bank.name, result.merge.imported, result.merge.duplicated));
        }
    }

    /** 单题库进度备份必须经用户确认后按 uuid / bankId 合并恢复。 */
    private void importFullBackup(byte[] data) throws Exception {
        BackupManager.DecodedBackup decoded = backupRepository.decodeBackupOnly(data);
        // 优先使用 uuid 命中的本地题库；本地缺失时回退清单信息，恢复阶段会跳过
        String bankId = decoded.targetBank != null ? decoded.targetBank.bankId
                : (decoded.backup.bankId != null ? decoded.backup.bankId : decoded.backup.uuid);
        String name = decoded.targetBank != null ? decoded.targetBank.name : decoded.backup.name;
        pendingRestore.postValue(new RestoreSummary(bankId, name, data));
    }

    /** 确认覆盖恢复（对应 handleRestoreConfirm） */
    public void confirmRestore() {
        RestoreSummary s = pendingRestore.getValue();
        if (s == null) {
            return;
        }
        pendingRestore.setValue(null);
        importing = true;
        // 恢复进度与题库导入共用同一进度提示框
        importBusy.postValue(appContext.getString(R.string.restore_loading));
        diskIO.execute(() -> {
            try {
                BackupManager.RestoreResult r = backupRepository.importBackup(s.rawBytes);
                reloadSnapshot();
                if (r.skippedBankCount > 0) {
                    postToast(appContext.getString(R.string.restore_bank_missing_format,
                            s.bankName));
                } else {
                    postToast(appContext.getString(R.string.restore_done_format, s.bankName));
                }
            } catch (Throwable t) {
                postErrorDialog(appContext.getString(R.string.restore_failed_format, msg(t)));
            } finally {
                importing = false;
                importBusy.postValue(null);
            }
        });
    }

    /** 取消恢复（对应 handleRestoreCancel） */
    public void cancelRestore() {
        pendingRestore.setValue(null);
        postToast(appContext.getString(R.string.restore_cancelled));
    }

    // ===== 导出 =====

    /** 导出当前题库的学习进度（单个 JSON）到 SAF 目标。 */
    public void onExportTargetPicked(Uri uri) {
        if (uri == null || exporting) {
            return;
        }
        exporting = true;
        diskIO.execute(() -> {
            try {
                byte[] content = backupRepository.exportBackup();
                try (OutputStream os = appContext.getContentResolver().openOutputStream(uri)) {
                    if (os == null) {
                        throw new IOException(
                                appContext.getString(R.string.export_open_target_failed));
                    }
                    os.write(content);
                }
                postToast(appContext.getString(R.string.export_done));
            } catch (Throwable t) {
                postToast(appContext.getString(R.string.export_failed_format, msg(t)));
            } finally {
                exporting = false;
            }
        });
    }

    // ===== 工具 =====

    private byte[] readBytesFromUri(Uri uri) throws IOException {
        try (InputStream is = appContext.getContentResolver().openInputStream(uri);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (is == null)
                throw new IOException(appContext.getString(R.string.file_open_failed));
            byte[] buffer = new byte[8192];
            int count;
            while ((count = is.read(buffer)) > 0)
                output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = appContext.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String msg(Throwable t) {
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    /** 快照中的当前题库：优先 activeBankId，其次第一个题库。 */
    private static String resolveActiveBankId(UiState state) {
        if (state == null || state.banks == null || state.banks.isEmpty())
            return "";
        String active = state.activeBankId == null ? "" : state.activeBankId;
        for (app.quiz.model.BankUi bank : state.banks) {
            if (bank != null && bank.bankId != null && bank.bankId.equals(active))
                return active;
        }
        String first = state.banks.get(0).bankId;
        return first == null ? "" : first;
    }

    private void postToast(String message) {
        toastEvent.postValue(new Event<>(message));
    }

    /** 导入 / 恢复失败等长错误走对话框，完整展示原始异常信息（Toast 会截断）。 */
    private void postErrorDialog(String message) {
        errorDialogEvent.postValue(new Event<>(message));
    }

    /** 单次事件包装：观察侧消费后不再重放（防配置重建/重订阅时 Toast 重复弹出） */
    public static final class Event<T> {
        public final T content;
        private boolean handled;

        Event(T content) {
            this.content = content;
        }

        /** 首次调用返回 true 并标记已消费；重复调用返回 false */
        public boolean markHandled() {
            boolean was = handled;
            handled = true;
            return !was;
        }
    }

    /** 单题库进度恢复确认信息（保留原始 JSON 字节，确认时直接复用） */
    public static final class RestoreSummary {
        public final String bankId;
        public final String bankName;
        public final byte[] rawBytes;

        RestoreSummary(String bankId, String bankName, byte[] rawBytes) {
            this.bankId = bankId;
            this.bankName = bankName;
            this.rawBytes = rawBytes;
        }
    }

}

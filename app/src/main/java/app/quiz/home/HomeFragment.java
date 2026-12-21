package app.quiz.home;

import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import app.quiz.BuildConfig;
import app.quiz.R;
import app.quiz.common.AnchoredMenu;
import app.quiz.data.repository.SemanticEmbeddingRepository;
import app.quiz.databinding.FragmentHomeBinding;
import app.quiz.model.BankUi;
import app.quiz.model.UiState;

import dagger.hilt.android.AndroidEntryPoint;
import javax.inject.Inject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * 首页：当前题库卡片（右上角操作菜单）+ 章节答题卡片（开始/错题）+ 背题记忆入口 +
 * 题库导入 / 进度导入（OpenDocument）/ 进度备份（CreateDocument）/ 恢复确认弹窗。
 */
@AndroidEntryPoint
public class HomeFragment extends Fragment {

    @Inject
    @app.quiz.di.DiskIO
    Executor diskIO;

    private FragmentHomeBinding binding;
    private HomeViewModel viewModel;
    /** 导入/恢复过程提示对话框（随 importBusy 文案显示与撤下） */
    private androidx.appcompat.app.AlertDialog importDialog;
    /** 当前打开的锚定菜单（随页面销毁一并关闭，避免遮罩残留在宿主上） */
    private AnchoredMenu menuOverlay;
    private BankUi activeBank;
    /** 当前首页快照是否为空态（无题库），用于隐藏「切换题库」菜单项 */
    private boolean currentEmpty = true;
    /** 语义向量 / 聚类后台任务的实时进度与当前题库的持久化聚类统计 */
    private SemanticEmbeddingRepository.ClusterProgress clusterProgress;
    private SemanticEmbeddingRepository.BankClusterStats clusterStats;

    private ActivityResultLauncher<String[]> questionBankImportLauncher;
    private ActivityResultLauncher<String[]> progressImportLauncher;
    private ActivityResultLauncher<String> exportLauncher;

    // 题库导入只接受 ZIP，进度导入只接受 JSON，入口和处理逻辑完全独立。
    private static final String[] IMPORT_MIME_TYPES = { "application/zip" };
    /** 进度备份为单个 JSON 文件；部分文件管理器把 .json 归到 text/plain 或 octet-stream */
    private static final String[] PROGRESS_MIME_TYPES = {
            "application/json", "text/plain", "application/octet-stream" };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(this).get(HomeViewModel.class);

        questionBankImportLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                uri -> viewModel.onQuestionBankImportPicked(uri));
        progressImportLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                uri -> viewModel.onProgressImportPicked(uri));
        exportLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/json"),
                this::onExportPicked);

        // 章节卡片改用 LinearLayout 静态 inflate（规避 ScrollView 嵌套 RecyclerView 测量 bug）
        binding.chaptersContainer.removeAllViews();

        binding.btnImportEmpty.setOnClickListener(
                v -> questionBankImportLauncher.launch(IMPORT_MIME_TYPES));
        binding.memorizeEntry.setOnClickListener(v -> navigateMemorize());

        // 右上角全局菜单（当前题库操作 + 题库切换/导入 + 关于）
        binding.btnMore.setOnClickListener(v -> showMoreMenu(v));

        // 模式卡点击通过 inflate 时 setOnClickListener 设置，此处无需额外绑定

        viewModel.getSnapshot().observe(getViewLifecycleOwner(), this::render);
        viewModel.getChapters().observe(getViewLifecycleOwner(), this::renderChapters);
        viewModel.getToastEvent().observe(getViewLifecycleOwner(), event -> {
            if (event == null || event.content == null || event.content.isEmpty())
                return;
            // 单次消费：配置重建/重订阅时不重复弹出
            if (!event.markHandled())
                return;
            Toast.makeText(requireContext(), event.content, Toast.LENGTH_LONG).show();
        });
        // 导入 / 恢复失败等长错误用对话框完整展示，避免 Toast 截断看不到具体文件名
        viewModel.getErrorDialogEvent().observe(getViewLifecycleOwner(), event -> {
            if (event == null || event.content == null || event.content.isEmpty())
                return;
            if (!event.markHandled())
                return;
            Drawable errorIcon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_alert_circle);
            if (errorIcon != null) {
                errorIcon.mutate().setTint(com.google.android.material.color.MaterialColors
                        .getColor(requireView(), com.google.android.material.R.attr.colorError));
            }
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.error_detail)
                    .setIcon(errorIcon)
                    .setMessage(event.content)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        });
        viewModel.getPendingRestore().observe(getViewLifecycleOwner(), summary -> {
            if (summary == null)
                return;
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.import_progress)
                    .setMessage(getString(R.string.restore_confirm_message_format,
                            summary.bankName))
                    .setPositiveButton(R.string.import_progress, (d, w) -> viewModel.confirmRestore())
                    .setNegativeButton(android.R.string.cancel, (d, w) -> viewModel.cancelRestore())
                    .setCancelable(false)
                    .show();
        });

        // 导入/恢复执行期间的进度提示对话框（文案随阶段更新，null 时撤下）
        viewModel.getImportBusy().observe(getViewLifecycleOwner(), text -> {
            if (text == null || text.isEmpty()) {
                dismissImportBusy();
            } else {
                showImportBusy(text);
            }
        });

        viewModel.getClusterStats().observe(getViewLifecycleOwner(), stats -> clusterStats = stats);
        viewModel.getClusterProgress().observe(getViewLifecycleOwner(), progress -> {
            boolean wasRunning = clusterProgress != null && clusterProgress.running;
            clusterProgress = progress;
            // 后台任务结束后重读数据库，刷新「已完成 / 未完成」的持久化统计
            if (wasRunning && (progress == null || !progress.running)) {
                viewModel.load();
            }
        });

        viewModel.load();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 二级页（答题/背题）改为独立 Activity 后，返回时刷新进度卡片
        if (viewModel != null) {
            viewModel.load();
        }
    }

    /** 多题库时点击题库卡片弹出切换列表；只有 1 个题库时引导去导入 */
    private void showBankSwitchDialog() {
        UiState s = viewModel.getSnapshot().getValue();
        if (s == null || s.banks == null)
            return;
        if (s.banks.size() == 1) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.switch_bank_title)
                    .setMessage(R.string.switch_bank_single_message)
                    .setPositiveButton(R.string.action_import_now,
                            (d, w) -> questionBankImportLauncher.launch(IMPORT_MIME_TYPES))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        int count = s.banks.size();
        String[] names = new String[count];
        int checked = 0;
        for (int i = 0; i < count; i++) {
            BankUi b = s.banks.get(i);
            names[i] = getString(R.string.bank_name_with_count_format,
                    b.name == null || b.name.isEmpty()
                            ? getString(R.string.bank_unnamed) : b.name,
                    b.questionCount);
            if (b.isActive(s.activeBankId))
                checked = i;
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.switch_bank_title)
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    viewModel.switchBank(s.banks.get(which).bankId);
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void render(UiState s) {
        if (s == null)
            return;
        boolean empty = s.banks == null || s.banks.isEmpty();
        currentEmpty = empty;
        binding.contentScroll.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) {
            if (!binding.emptyAnim.isAnimating())
                binding.emptyAnim.playAnimation();
        } else if (binding.emptyAnim.isAnimating()) {
            binding.emptyAnim.pauseAnimation();
        }
        // 空态由 empty_state 提供导入入口，更多菜单始终可用
        if (empty) {
            activeBank = null;
            binding.bankHeader.setVisibility(View.GONE);
            return;
        }
        binding.bankHeader.setVisibility(View.VISIBLE);

        activeBank = null;
        for (BankUi b : s.banks) {
            if (b.isActive(s.activeBankId)) {
                activeBank = b;
                break;
            }
        }
        if (activeBank == null)
            activeBank = s.banks.get(0);

        binding.bankName.setText(activeBank.name);
        binding.bankCount.setText(getString(R.string.bank_count_format, activeBank.questionCount));
    }

    /** 语义聚类状态：进行中显示实时进度，空闲时回落到数据库中的持久化结果。 */
    private String buildClusterStatusText() {
        SemanticEmbeddingRepository.ClusterProgress progress = clusterProgress;
        if (progress != null && progress.running) {
            return progress.clustering
                    ? getString(R.string.bank_cluster_status_clustering)
                    : getString(R.string.bank_cluster_status_embedding,
                            progress.processed, progress.total);
        }
        if (progress != null && progress.failed) {
            return getString(R.string.bank_cluster_status_failed);
        }
        SemanticEmbeddingRepository.BankClusterStats stats = clusterStats;
        if (stats == null || stats.total <= 0) {
            return null;
        }
        if (stats.clustered >= stats.total && stats.groups > 0) {
            return getString(R.string.bank_cluster_status_done, stats.total, stats.groups);
        }
        return getString(R.string.bank_cluster_status_pending, stats.clustered, stats.total);
    }

    // ========= 章节答题卡片：按 chapter 分组，每章节一张卡 =========

    private void renderChapters(java.util.List<app.quiz.model.ChapterUi> chapterList) {
        if (binding == null)
            return;
        binding.chaptersContainer.removeAllViews();
        boolean noChapters = chapterList == null || chapterList.isEmpty();
        binding.chaptersLabel.setVisibility(noChapters ? View.GONE : View.VISIBLE);
        if (noChapters)
            return;

        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(requireContext());
        for (app.quiz.model.ChapterUi chapter : chapterList) {
            com.google.android.material.card.MaterialCardView card =
                    (com.google.android.material.card.MaterialCardView) inflater.inflate(
                            R.layout.item_chapter_card, binding.chaptersContainer, false);

            android.widget.TextView title = card.findViewById(R.id.chapter_title);
            android.widget.TextView progress = card.findViewById(R.id.chapter_progress);
            title.setText(chapter.displayName(getString(R.string.chapter_default)));
            // 顺序练习进度：已完成直接标记，未完成显示已答数（导入进度恢复后即时可见）
            if (chapter.sequentialCompleted) {
                progress.setText(R.string.chapter_progress_done);
                progress.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_success));
            } else {
                progress.setText(getString(R.string.chapter_progress_format,
                        Math.min(chapter.sequentialDoneCount, chapter.questionCount),
                        chapter.questionCount));
                progress.setTextColor(ContextCompat.getColor(requireContext(),
                        R.color.semantic_on_surface_variant));
            }

            // 章节必须在顺序练习中全部答完后，才开始权重优先
            card.findViewById(R.id.btn_start_chapter).setOnClickListener(v -> {
                String mode = chapter.sequentialCompleted
                        ? app.quiz.model.QuizMode.WEIGHTED
                        : app.quiz.model.QuizMode.SEQUENTIAL;
                navigateQuiz(mode, chapter.chapter);
            });
            // 章节内没有错题时禁用「错题练习」，避免进入空列表
            android.view.View wrongBtn = card.findViewById(R.id.btn_wrong_chapter);
            boolean hasWrong = chapter.wrongCount > 0;
            wrongBtn.setEnabled(hasWrong);
            wrongBtn.setAlpha(hasWrong ? 1f : 0.45f);
            wrongBtn.setOnClickListener(hasWrong
                    ? v -> navigateQuiz(app.quiz.model.QuizMode.WRONG, chapter.chapter)
                    : null);

            binding.chaptersContainer.addView(card);
        }
    }

    private void navigateQuiz(String mode, String chapter) {
        Intent intent = new Intent(requireContext(), app.quiz.quiz.QuizActivity.class);
        intent.putExtra("mode", mode);
        intent.putExtra("bankId", resolveNavigateBankId());
        // 空串表示默认章节；null 才表示整库（此处始终按章节进入）
        intent.putExtra("chapter", chapter == null ? "" : chapter);
        startActivity(intent);
    }

    // ========= 右上角全局菜单：当前题库操作 + 切换题库 / 导入题库 / 关于 =========
    private void showMoreMenu(View anchor) {
        dismissOpenMenu();
        List<AnchoredMenu.Item> items = new ArrayList<>();
        if (!currentEmpty) {
            // 当前题库操作：字形语义与目标（进度/当前题库）明确，危险操作分组置底并标红
            items.add(AnchoredMenu.Item.section(
                    getString(R.string.menu_section_current_bank), false));
            items.add(new AnchoredMenu.Item(R.id.action_import_progress, R.drawable.ic_import,
                    getString(R.string.import_progress)));
            items.add(new AnchoredMenu.Item(R.id.action_export_progress, R.drawable.ic_export,
                    getString(R.string.export_progress)));
            items.add(new AnchoredMenu.Item(R.id.action_reset_bank, R.drawable.ic_refresh,
                    getString(R.string.bank_manage_reset), true, true));
            items.add(new AnchoredMenu.Item(R.id.action_delete_bank, R.drawable.ic_trash,
                    getString(R.string.bank_manage_delete), true, false));
            items.add(AnchoredMenu.Item.section(
                    getString(R.string.menu_section_general), true));
            items.add(new AnchoredMenu.Item(R.id.action_switch_bank, R.drawable.ic_shuffle,
                    getString(R.string.bank_manage_switch)));
        }
        items.add(new AnchoredMenu.Item(R.id.action_import_bank, R.drawable.ic_import,
                getString(R.string.import_question_bank)));
        items.add(new AnchoredMenu.Item(R.id.action_about, R.drawable.ic_document,
                getString(R.string.home_about)));

        menuOverlay = AnchoredMenu.show(requireActivity(), anchor, items, id -> {
            if (id == R.id.action_delete_bank) {
                confirmDeleteBank();
            } else if (id == R.id.action_reset_bank) {
                confirmResetBank();
            } else if (id == R.id.action_import_progress) {
                progressImportLauncher.launch(PROGRESS_MIME_TYPES);
            } else if (id == R.id.action_export_progress) {
                exportLauncher.launch(buildBackupFileName());
            } else if (id == R.id.action_switch_bank) {
                showBankSwitchDialog();
            } else if (id == R.id.action_import_bank) {
                questionBankImportLauncher.launch(IMPORT_MIME_TYPES);
            } else if (id == R.id.action_about) {
                showAboutDialog();
            }
        });
    }

    private void showAboutDialog() {
        String message = getString(R.string.about_message, BuildConfig.VERSION_NAME);
        String clusterStatus = buildClusterStatusText();
        if (clusterStatus != null) {
            message = message + clusterStatus;
        }
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.about_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void navigateMemorize() {
        Intent intent = new Intent(requireContext(), app.quiz.memorize.MemorizeActivity.class);
        intent.putExtra("bankId", resolveNavigateBankId());
        // 页面进入动画：API 34+ 由 MemorizeActivity#registerPredictiveBackTransitions() 接管，
        // API < 34 由主题 AppTheme.WindowAnimation 提供等价的滑动 + 渐隐动画
        startActivity(intent);
    }

    /**
     * 跳转答题/背题前解析目标 bankId：
     * 1) 优先使用 switchBank 同步写入的 mirror（避免 LiveData 异步刷新竞态）；
     * 2) 否则回退到当前 render() 缓存的 activeBank；
     * 3) 最后回退到 snapshot 中的 activeBankId。
     */
    private String resolveNavigateBankId() {
        String pending = viewModel.getPendingActiveBankId();
        if (pending != null && !pending.isEmpty())
            return pending;
        if (activeBank != null && activeBank.bankId != null && !activeBank.bankId.isEmpty())
            return activeBank.bankId;
        UiState s = viewModel.getSnapshot().getValue();
        if (s != null && s.activeBankId != null && !s.activeBankId.isEmpty())
            return s.activeBankId;
        return "";
    }

    private void confirmResetBank() {
        if (activeBank == null) {
            return;
        }
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.bank_manage_reset)
                .setMessage(getString(R.string.bank_reset_confirm, activeBank.name,
                        activeBank.doneCount, activeBank.questionCount, activeBank.wrongCount))
                .setPositiveButton(R.string.bank_manage_reset,
                        (d, w) -> viewModel.resetBank(activeBank.bankId))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        // 破坏性操作：确认按钮文字标红，警示用户
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setTextColor(androidx.core.content.ContextCompat.getColor(
                        requireContext(), R.color.brand_error));
    }

    private void confirmDeleteBank() {
        if (activeBank == null) {
            return;
        }
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.bank_manage_delete)
                .setMessage(getString(R.string.bank_delete_confirm, activeBank.name,
                        activeBank.questionCount, activeBank.doneCount, activeBank.wrongCount))
                .setPositiveButton(R.string.bank_manage_delete,
                        (d, w) -> viewModel.deleteBank(activeBank.bankId))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        // 破坏性操作：确认按钮文字标红，警示用户
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setTextColor(androidx.core.content.ContextCompat.getColor(
                        requireContext(), R.color.brand_error));
    }

    /**
     * 备份默认文件名：backup_题库名_yyyyMMdd-HHmmss.json。
     * 题库名中的路径分隔符、通配符等非法字符统一替换为下划线，并限制长度避免超长文件名。
     */
    private String buildBackupFileName() {
        String name = activeBank != null && activeBank.name != null ? activeBank.name.trim() : "";
        if (name.isEmpty())
            name = getString(R.string.bank_name_fallback);
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.length() > 40)
            name = name.substring(0, 40);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        return "backup_" + name + "_" + stamp + ".json";
    }

    private void onExportPicked(Uri uri) {
        if (uri != null)
            viewModel.onExportTargetPicked(uri);
    }

    /** 显示/更新导入提示对话框（不可取消，已显示时仅更新文案） */
    private void showImportBusy(String text) {
        if (binding == null)
            return;
        if (importDialog == null || !importDialog.isShowing()) {
            View content = getLayoutInflater().inflate(R.layout.dialog_importing, null, false);
            importDialog = new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.import_busy_title)
                    .setView(content)
                    .setCancelable(false)
                    .create();
            importDialog.show();
        }
        android.widget.TextView tv = importDialog.findViewById(R.id.importing_text);
        if (tv != null)
            tv.setText(text);
    }

    private void dismissImportBusy() {
        if (importDialog != null) {
            importDialog.dismiss();
            importDialog = null;
        }
    }

    /**
     * 连续快速点击触发按钮时，先关掉已打开的菜单：
     * 避免上一层的遮罩与卡片残留在宿主上，也避免旧实例引用被覆盖后无法关闭。
     */
    private void dismissOpenMenu() {
        if (menuOverlay != null) {
            menuOverlay.dismiss();
            menuOverlay = null;
        }
    }

    @Override
    public void onDestroyView() {
        dismissOpenMenu();
        dismissImportBusy();
        binding = null;
        super.onDestroyView();
    }
}

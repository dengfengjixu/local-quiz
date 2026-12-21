package app.quiz.quiz;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import android.app.Activity;

import app.quiz.R;
import app.quiz.databinding.FragmentQuizBinding;
import app.quiz.model.QuizMode;
import app.quiz.common.Haptics;
import app.quiz.common.InlineMarkdown;
import app.quiz.common.QuestionImageLoader;

import dagger.hilt.android.AndroidEntryPoint;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 答题页：状态机渲染（LOADING/QUESTION/COMPLETE/EMPTY）+ 选项动态样式 +
 * 触感反馈 + 键盘快捷键（数字选择、回车提交/下一题）。
 */
@AndroidEntryPoint
public class QuizFragment extends Fragment {

    private FragmentQuizBinding binding;
    private QuizViewModel viewModel;
    private LayoutInflater inflater;

    /** 当前是否宽屏（横屏 / 平板）两栏布局 */
    private boolean wideLayout = false;

    /** 已触发过判答反馈（震动/动画）的题目标识：旋转等重渲染不得重复触发 */
    private String answeredFeedbackKey = "";

    /** 当前空态插画资源：按模式切换，变化时才重载组合 */
    private int currentEmptyRes;

    /** 上一次渲染的阶段：用于「进入完成页只播一次」的边沿判断 */
    private int lastRenderedPhase = -1;

    /** 空态插画按模式区分：错题=错题本0，权重=权重柱状图，顺序=空试卷 */
    private int emptyResFor(String mode) {
        if (QuizMode.WRONG.equals(mode))
            return R.raw.empty;
        if (QuizMode.WEIGHTED.equals(mode))
            return R.raw.empty_weighted;
        return R.raw.empty_paper;
    }

    /**
     * 空态动画播放：setAnimation 为异步加载，组合就绪前调用 playAnimation 会被
     * Lottie 内部忽略（composition 为 null 直接返回），导致图标空白；改为加载
     * 完成回调内显式 setComposition + playAnimation，时序确定。
     */
    private void playEmptyAnim(int res) {
        com.airbnb.lottie.LottieCompositionFactory.fromRawRes(requireContext(), res)
                .addListener(composition -> {
                    if (binding == null || !isAdded())
                        return;
                    binding.emptyAnim.setComposition(composition);
                    binding.emptyAnim.playAnimation();
                })
                .addFailureListener(t -> android.util.Log.e("QuizFragment", "空态动画加载失败", t));
    }

    /**
     * 庆祝动画：组合就绪前 playAnimation 会被忽略，需在加载回调内播放；
     * 进入完成页统一从第 0 帧重播，避免上次停在末帧导致无动画。
     */
    private void playCompleteAnim() {
        if (binding.completeAnim.getComposition() != null) {
            binding.completeAnim.setProgress(0f);
            binding.completeAnim.playAnimation();
            return;
        }
        com.airbnb.lottie.LottieCompositionFactory.fromRawRes(requireContext(), R.raw.celebrate)
                .addListener(composition -> {
                    if (binding == null || !isAdded()
                            || lastRenderedPhase != QuizViewModel.QuizUiState.PHASE_COMPLETE)
                        return;
                    binding.completeAnim.setComposition(composition);
                    binding.completeAnim.setProgress(0f);
                    binding.completeAnim.playAnimation();
                })
                .addFailureListener(t -> android.util.Log.e("QuizFragment", "庆祝动画加载失败", t));
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentQuizBinding.inflate(inflater, container, false);
        this.inflater = inflater;
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(this).get(QuizViewModel.class);

        Bundle args = getArguments();
        String mode = args != null ? args.getString("mode", QuizMode.SEQUENTIAL) : QuizMode.SEQUENTIAL;
        String bankId = args != null ? args.getString("bankId", "") : "";
        String chapter = args != null && args.containsKey("chapter")
                ? args.getString("chapter", "")
                : null;
        viewModel.start(mode, bankId, chapter);

        binding.submitBtn.setOnClickListener(v -> {
            Haptics.tick(v);
            QuizViewModel.QuizUiState s = viewModel.getState().getValue();
            if (s != null && s.submitted)
                viewModel.next();
            else
                viewModel.submit();
        });
        binding.reviewWrongBtn.setOnClickListener(v -> {
            Haptics.tick(v);
            viewModel.reviewWrong();
        });
        binding.backHomeBtn.setOnClickListener(v -> {
            Activity activity = getActivity();
            if (activity != null) {
                activity.finish();
            }
        });
        binding.emptyBackBtn.setOnClickListener(v -> {
            Haptics.tick(v);
            Activity activity = getActivity();
            if (activity != null) {
                activity.finish();
            }
        });

        // 题目 ID chip：点击复制到剪贴板
        binding.questionIdChip.setOnClickListener(v -> {
            QuizViewModel.QuizUiState s = viewModel.getState().getValue();
            if (s == null || s.question == null || s.question.id == null)
                return;
            Haptics.tick(v);
            copyQuestionId(s.question.id);
        });

        // 键盘快捷键：1-9 选中选项，Enter 提交/下一题
        binding.getRoot().setFocusableInTouchMode(true);
        binding.getRoot().requestFocus();
        binding.getRoot().setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN)
                return false;
            QuizViewModel.QuizUiState s = viewModel.getState().getValue();
            if (s == null || s.phase != QuizViewModel.QuizUiState.PHASE_QUESTION)
                return false;
            if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_9) {
                int idx = keyCode - KeyEvent.KEYCODE_1;
                if (s.displayOptions != null && idx < s.displayOptions.size()) {
                    Haptics.tick(v);
                    viewModel.selectOption(idx);
                    return true;
                }
            }
            if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (s.submitted)
                    viewModel.next();
                else if (s.canSubmit)
                    viewModel.submit();
                return true;
            }
            return false;
        });

        viewModel.getState().observe(getViewLifecycleOwner(), this::renderState);

        // 横屏 / 平板：布局宽度变化（含运行时旋转）时重新应用两栏布局
        binding.getRoot().addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)
                        -> applyResponsiveLayout());
        binding.getRoot().post(this::applyResponsiveLayout);

    }

    /**
     * 宽屏（横屏 / 平板，宽度 ≥ 600dp）切换为左右两栏：
     * 左栏题干，右栏选项、答题结果与解析；竖屏保持上下堆叠。
     * Activity 声明了 configChanges，旋转不会重建视图，故由布局回调重新应用。
     */
    private void applyResponsiveLayout() {
        if (binding == null)
            return;
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        if (wide == wideLayout)
            return;
        wideLayout = wide;

        binding.columnsContainer.setOrientation(
                wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        float density = getResources().getDisplayMetrics().density;
        LinearLayout.LayoutParams questionLp =
                (LinearLayout.LayoutParams) binding.questionCard.getLayoutParams();
        LinearLayout.LayoutParams answerLp =
                (LinearLayout.LayoutParams) binding.answerColumn.getLayoutParams();
        if (wide) {
            questionLp.width = 0;
            questionLp.weight = 1f;
            answerLp.width = 0;
            answerLp.weight = 1f;
            answerLp.topMargin = 0;
            answerLp.setMarginStart(Math.round(16 * density));
        } else {
            questionLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            questionLp.weight = 0f;
            answerLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            answerLp.weight = 0f;
            answerLp.topMargin = Math.round(12 * density);
            answerLp.setMarginStart(0);
        }
        binding.questionCard.setLayoutParams(questionLp);
        binding.answerColumn.setLayoutParams(answerLp);

        // 布局切换后按新状态重渲染（结果区仍只在判答后显示）
        QuizViewModel.QuizUiState s = viewModel == null ? null : viewModel.getState().getValue();
        if (s != null)
            renderState(s);
    }

    /** 将题目 ID 写入系统剪贴板，并给出轻量提示 */
    private void copyQuestionId(String questionId) {
        Context ctx = requireContext();
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null)
            return;
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.question_id_clip_label), questionId));
        Toast.makeText(ctx, getString(R.string.question_id_copied, questionId), Toast.LENGTH_SHORT).show();
    }

    private void renderState(QuizViewModel.QuizUiState s) {
        if (s == null)
            return;
        // 没有可展示的题目时不保留空白 Header；三种答题模式共用此逻辑
        boolean hasQuizContent = s.phase == QuizViewModel.QuizUiState.PHASE_QUESTION
                || s.phase == QuizViewModel.QuizUiState.PHASE_COMPLETE;
        binding.quizHeader.setVisibility(hasQuizContent ? View.VISIBLE : View.GONE);
        binding.modeChip.setText(modeTitle(s.mode));
        binding.loadingState.setVisibility(s.phase == QuizViewModel.QuizUiState.PHASE_LOADING
                ? View.VISIBLE
                : View.GONE);
        // 显示时播放、隐藏时暂停，播放时机统一由代码控制，避免不可见时逐帧刷新
        if (s.phase == QuizViewModel.QuizUiState.PHASE_LOADING) {
            if (!binding.loadingAnim.isAnimating())
                binding.loadingAnim.playAnimation();
        } else if (binding.loadingAnim.isAnimating()) {
            binding.loadingAnim.pauseAnimation();
        }
        binding.emptyState.setVisibility(s.phase == QuizViewModel.QuizUiState.PHASE_EMPTY
                ? View.VISIBLE
                : View.GONE);
        if (s.phase == QuizViewModel.QuizUiState.PHASE_EMPTY) {
            int res = emptyResFor(s.mode);
            if (res != currentEmptyRes) {
                currentEmptyRes = res;
                playEmptyAnim(res);
            } else if (!binding.emptyAnim.isAnimating()) {
                binding.emptyAnim.playAnimation();
            }
        } else if (binding.emptyAnim.isAnimating()) {
            binding.emptyAnim.pauseAnimation();
        }
        if (s.phase == QuizViewModel.QuizUiState.PHASE_EMPTY) {
            binding.emptyText.setText(s.reason != null && !s.reason.isEmpty()
                    ? s.reason
                    : getString(R.string.quiz_empty_default));
        }
        binding.completeArea.setVisibility(s.phase == QuizViewModel.QuizUiState.PHASE_COMPLETE
                ? View.VISIBLE
                : View.GONE);
        // 完成庆祝动画：仅在进入完成页时播放一次，离开完成页立即暂停，避免重复播放与不可见刷新
        if (s.phase == QuizViewModel.QuizUiState.PHASE_COMPLETE) {
            if (lastRenderedPhase != s.phase)
                playCompleteAnim();
        } else if (binding.completeAnim.isAnimating()) {
            binding.completeAnim.pauseAnimation();
        }
        binding.contentScroll.setVisibility(s.phase == QuizViewModel.QuizUiState.PHASE_QUESTION
                ? View.VISIBLE
                : View.GONE);
        // 仅答题阶段显示底部提交栏；加载、空态与完成页均隐藏
        binding.submitBar.setVisibility(s.phase == QuizViewModel.QuizUiState.PHASE_QUESTION
                ? View.VISIBLE
                : View.GONE);

        if (s.phase == QuizViewModel.QuizUiState.PHASE_QUESTION && s.question != null)
            renderQuestion(s);
        if (s.phase == QuizViewModel.QuizUiState.PHASE_COMPLETE)
            renderComplete(s);
        lastRenderedPhase = s.phase;
    }

    private void renderQuestion(QuizViewModel.QuizUiState s) {
        binding.indexBadge.setText(getString(R.string.quiz_index_format, s.index + 1, s.total));

        // 分类 / questionID chip（题型已由选项图标表达：radio=单选/判断，checkbox=多选）
        // 分类 chip：题库未填 category 时隐藏
        if (s.question.category != null && !s.question.category.isEmpty()) {
            binding.questionCategoryChip.setVisibility(View.VISIBLE);
            binding.questionCategoryChip.setText(s.question.category);
            startIcon(binding.questionCategoryChip, R.drawable.ic_tag,
                    ContextCompat.getColor(binding.getRoot().getContext(),
                            R.color.semantic_on_surface_variant),
                    14);
        } else {
            binding.questionCategoryChip.setVisibility(View.GONE);
        }

        binding.questionIdChip.setText(s.question.id);

        binding.questionContent.setText(InlineMarkdown.render(s.question.content));
        QuestionImageLoader.bind(binding.questionImage, s.question.imagePath);

        // 判答结果与解析：仅提交后展示（宽屏时作为右栏内容，未提交不占位）
        binding.resultCard.setVisibility(s.submitted ? View.VISIBLE : View.GONE);
        binding.resultRow.setVisibility(s.submitted ? View.VISIBLE : View.GONE);
        String explain = s.question.explain;
        boolean hasExplain = explain != null && !explain.trim().isEmpty();
        binding.explainBlock.setVisibility(s.submitted && hasExplain ? View.VISIBLE : View.GONE);
        if (s.submitted) {
            int color = s.resultCorrect
                    ? ContextCompat.getColor(binding.getRoot().getContext(), R.color.brand_success)
                    : ContextCompat.getColor(binding.getRoot().getContext(), R.color.brand_error);
            binding.resultText.setText(s.resultCorrect
                    ? R.string.result_correct
                    : R.string.result_wrong);
            binding.resultText.setTextColor(color);
            // 判答震动与动画只在第一次判答时触发：旋转屏幕/两栏重排会重渲染
            // 同一条已判答状态，若不拦住就会再次震动并重播动画。
            String feedbackKey = s.index + ":" + s.question.id;
            if (!feedbackKey.equals(answeredFeedbackKey)) {
                answeredFeedbackKey = feedbackKey;
                binding.resultAnim.setAnimation(s.resultCorrect
                        ? R.raw.answer_correct
                        : R.raw.answer_wrong);
                binding.resultAnim.playAnimation();
                if (s.resultCorrect)
                    Haptics.confirm(binding.getRoot());
                else
                    Haptics.reject(binding.getRoot());
            }
            binding.expectedText.setText(getString(R.string.expected_prefix, correctAnswerText(s)));
            if (hasExplain)
                binding.explainText.setText(InlineMarkdown.render(explain));
            binding.submitBtn.setText(R.string.action_next);
        } else {
            // 未判答（含提交失败解锁重试）时清空标记，保证下次判答仍会震动反馈
            answeredFeedbackKey = "";
            binding.submitBtn.setText(R.string.submit_answer_text);
        }
        binding.submitBtn.setEnabled(s.submitted || s.canSubmit);

        // 选项渲染
        binding.optionsContainer.removeAllViews();
        List<QuizViewModel.QuizUiState.DisplayOption> options = s.displayOptions;
        Set<Integer> selected = new HashSet<>();
        if (s.selectedIndexes != null) {
            selected.addAll(s.selectedIndexes);
        }
        if (options == null)
            return;
        for (int i = 0; i < options.size(); i++) {
            final int idx = i;
            LinearLayout row = (LinearLayout) inflater.inflate(
                    R.layout.item_question_option, binding.optionsContainer, false);
            ((TextView) row.findViewById(R.id.option_label)).setText(options.get(i).label);
            ((TextView) row.findViewById(R.id.option_text))
                    .setText(InlineMarkdown.render(options.get(i).text));
            applyOptionStyle(row, s, idx, selected.contains(idx),
                    !"multiple".equals(s.question.type));
            row.setOnClickListener(v -> {
                if (s.submitted)
                    return;
                Haptics.tick(v);
                viewModel.selectOption(idx);
            });
            binding.optionsContainer.addView(row);
        }
    }

    /** 选项状态：选中(靛) / 正确(绿) / 错选(红) / 常规(白底描边)；单选/判断题用 radio 图标，多选用 checkbox */
    private void applyOptionStyle(LinearLayout row, QuizViewModel.QuizUiState s,
            int idx, boolean selected, boolean radio) {
        // 常规态：浅灰底、无描边（减少边框感）；仅判答揭示态保留彩色描边以强调结果
        int bgRes = R.color.semantic_surface_variant;
        int strokeRes = 0;
        int fgRes = R.color.semantic_on_surface;
        int markRes = radio ? R.drawable.ic_radio_unchecked : R.drawable.ic_checkbox_unchecked;
        boolean bold = false;

        if (s.submitted && viewModel.isCorrectOption(s, idx)) {
            bgRes = R.color.brand_success_container;
            strokeRes = R.color.brand_success;
            fgRes = R.color.brand_on_success_container;
            markRes = radio ? R.drawable.ic_radio_checked_green : R.drawable.ic_checkbox_checked_green;
            bold = true;
        } else if (s.submitted && selected) {
            bgRes = R.color.brand_error_container;
            strokeRes = R.color.brand_error;
            fgRes = R.color.brand_on_error_container;
            markRes = radio ? R.drawable.ic_radio_checked_red : R.drawable.ic_checkbox_checked_red;
            bold = true;
        } else if (!s.submitted && selected) {
            bgRes = R.color.brand_primary_container;
            fgRes = R.color.brand_on_primary_container;
            markRes = radio ? R.drawable.ic_radio_checked_indigo : R.drawable.ic_checkbox_checked_indigo;
            bold = true;
        }

        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(row, 14));
        d.setColor(ContextCompat.getColor(row.getContext(), bgRes));
        if (strokeRes != 0) {
            d.setStroke((int) dp(row, 1), ContextCompat.getColor(row.getContext(), strokeRes));
        }
        row.setBackground(d);

        ((ImageView) row.findViewById(R.id.option_checkbox)).setImageResource(markRes);
        TextView text = row.findViewById(R.id.option_text);
        text.setTextColor(ContextCompat.getColor(row.getContext(), fgRes));
        text.setTypeface(null, bold ? Typeface.BOLD : Typeface.NORMAL);
        // 字母标号：常规态用弱化色，选中/判答揭示态跟随选项前景色
        ((TextView) row.findViewById(R.id.option_label)).setTextColor(ContextCompat.getColor(
                row.getContext(), bold ? fgRes : R.color.semantic_on_surface_variant));
    }

    private void renderComplete(QuizViewModel.QuizUiState s) {
        // 动画播放统一在 renderState 的进入完成页边沿处理，这里只更新完成统计
        binding.statCorrect.setText(String.valueOf(s.correctCount));
        binding.statWrong.setText(String.valueOf(s.wrongCount));
        binding.statAccuracy.setText(getString(R.string.accuracy_format, s.accuracyPercent));
        if (s.wrongRoundCount > 0) {
            binding.reviewWrongBtn.setVisibility(View.VISIBLE);
            binding.reviewWrongBtn.setText(getString(R.string.review_wrong_format, s.wrongRoundCount));
        } else {
            binding.reviewWrongBtn.setVisibility(View.GONE);
        }
    }

    // —— 工具 ——

    /** 给 TextView 设置左侧 compound 图标（随文字着色） */
    private static void startIcon(TextView tv, int iconRes, int tint, int sizeDp) {
        Drawable d = ContextCompat.getDrawable(tv.getContext(), iconRes);
        if (d == null)
            return;
        d = DrawableCompat.wrap(d.mutate());
        DrawableCompat.setTint(d, tint);
        int px = Math.round(sizeDp * tv.getResources().getDisplayMetrics().density);
        d.setBounds(0, 0, px, px);
        tv.setCompoundDrawablesRelative(d, null, null, null);
    }

    private String modeTitle(String mode) {
        if (QuizMode.WEIGHTED.equals(mode))
            return getString(R.string.mode_weighted_title);
        if (QuizMode.WRONG.equals(mode))
            return getString(R.string.mode_wrong_title);
        return getString(R.string.mode_sequential_title);
    }

    private String correctAnswerText(QuizViewModel.QuizUiState s) {
        StringBuilder sb = new StringBuilder();
        List<QuizViewModel.QuizUiState.DisplayOption> options = s.displayOptions;
        for (int i = 0; options != null && i < options.size(); i++) {
            if (viewModel.isCorrectOption(s, i)) {
                if (sb.length() > 0)
                    sb.append("、");
                sb.append(options.get(i).label);
            }
        }
        return sb.toString();
    }

    private static float dp(View v, int value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    @Override
    public void onStart() {
        super.onStart();
        // 答题计时只在前台生效：回到前台后继续累计本题耗时
        if (viewModel != null)
            viewModel.onPageForeground();
    }

    @Override
    public void onStop() {
        // 触发条件：home、锁屏、切到其它页面；此处暂停计时，后台停留不计入答题耗时
        if (viewModel != null)
            viewModel.onPageBackground();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        binding = null;
        super.onDestroyView();
    }
}

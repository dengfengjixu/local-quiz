package app.quiz.quiz;

import android.content.Context;
import android.os.SystemClock;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import app.quiz.R;
import app.quiz.data.repository.ProgressRepository;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.repository.QuizRepository;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.di.DiskIO;
import app.quiz.model.QuestionSequence;
import app.quiz.model.QuizMode;
import app.quiz.model.SubmitResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executor;

import javax.inject.Inject;

import dagger.hilt.android.lifecycle.HiltViewModel;
import dagger.hilt.android.qualifiers.ApplicationContext;

/**
 * 答题会话 ViewModel：管理答题会话状态、判答结果与界面快照。
 * <p>
 * 设计要点：
 * <ul>
 * <li>使用 Fragment 作用域（{@code new ViewModelProvider(this)}），
 * 同实例内 mode+bankId 一致且未答完时恢复会话（可恢复会话语义）。</li>
 * <li>单一不可变 UI 状态 {@link QuizUiState}：所有派生值（进度、选项选中态、结果态、
 * 正确率）在 {@link #rebuildState()} 一次算齐，Fragment 零逻辑纯渲染。</li>
 * <li>判答单一数据源：{@code QuizRepository.submitAnswer}（Java 事务内即时落盘），
 * 返回的 expected 字段直接驱动选项正确性展示。</li>
 * <li>judge 题选项值修正映射：expected("true"/"false") ↔ value("A"/"B")。</li>
 * </ul>
 */
@HiltViewModel
public class QuizViewModel extends ViewModel {

    // ===== 依赖 =====
    private final QuizRepository quizRepository;
    private final QuestionRepository questionRepository;
    private final ProgressRepository progressRepository;
    private final Executor diskIO;
    private final Context appContext;

    // ===== 会话内存态（IO 线程写 / 经 state 快照暴露）=====
    private String mode = "";
    private String bankId = "";
    /** 章节范围：null=整库；空串=默认章节；其他=指定章节 */
    private String chapter = null;
    private List<String> questionIds = Collections.emptyList();
    private Map<String, QuestionEntity> questionsById = Collections.emptyMap();
    private int currentIndex = 0;
    // 并发容器：rebuildState 可能同时跑在 main（选答）与 IO（提交落盘/失败回滚）线程
    private final Map<String, Boolean> roundResults = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, String> roundExpected = new java.util.concurrent.ConcurrentHashMap<>();

    /** 选项乱序 RNG（全 ViewModel 共享，每题的排列在会话内缓存后保持稳定） */
    private static final Random OPTION_RNG = new Random();

    /**
     * 每题乱序选项缓存：会话内稳定，保证重渲染、判色与提交映射一致；
     * rebuildState 可能同时跑在 main / IO 线程，用 ConcurrentHashMap + computeIfAbsent 保证单次洗牌
     */
    private final Map<String, OptionOrder> optionOrdersById = new java.util.concurrent.ConcurrentHashMap<>();

    // ===== 答题态（main 线程写，submit 期间锁定；跨线程可见性由 volatile 保障）=====
    private volatile String userAnswer = null;
    private volatile boolean submitted = false;
    private volatile boolean resultCorrect = false;
    /** 当前题目在本页前台停留的累计时长（毫秒），后台时间不计入 */
    private long questionActiveMs = 0L;
    /** 前台计时起点（单调时钟），-1 表示当前未在计时 */
    private long timerRunningSince = -1L;
    /** 答题页是否处于前台；由 Fragment 的 onStart / onStop 驱动 */
    private boolean pageForeground = false;

    private final MutableLiveData<QuizUiState> state = new MutableLiveData<>(QuizUiState.IDLE);

    public LiveData<QuizUiState> getState() {
        return state;
    }


    @Inject
    public QuizViewModel(QuizRepository quizRepository, QuestionRepository questionRepository,
            ProgressRepository progressRepository,
            @DiskIO Executor diskIO, @ApplicationContext Context appContext) {
        this.quizRepository = quizRepository;
        this.questionRepository = questionRepository;
        this.progressRepository = progressRepository;
        this.diskIO = diskIO;
        this.appContext = appContext;
    }

    // ===== 会话启动 =====

    /**
     * 按 mode 启动/恢复会话（对应 store.startByMode）。
     * 恢复条件：内存中已有同 mode + 同 bankId 的未完成会话 → 直接复用（不重新洗牌）。
     */
    public void start(String quizMode, String quizBankId) {
        start(quizMode, quizBankId, null);
    }

    /**
     * 按 mode + 章节启动/恢复会话。
     * 恢复条件：mode、bankId、chapter 全部一致且有未完成会话。
     */
    public void start(String quizMode, String quizBankId, String chapterFilter) {
        boolean canResume = quizMode.equals(mode)
                && quizBankId.equals(bankId)
                && java.util.Objects.equals(chapterFilter, chapter)
                && !questionIds.isEmpty()
                && currentIndex < questionIds.size();
        if (canResume && state.getValue() != null
                && state.getValue().phase != QuizUiState.PHASE_IDLE) {
            // 恢复：仅重建快照（保留 currentIndex / roundResults / 答题态）
            resetAnswerState();
            rebuildState();
            return;
        }
        startByModeInternal(quizMode, quizBankId, false, chapterFilter);
    }

    /** 本轮错题重练（对应 handleReviewWrong → store.startWrongQuiz），强制开新一轮 */
    public void reviewWrong() {
        startByModeInternal(QuizMode.WRONG, bankId, true, chapter);
    }

    private void startByModeInternal(String quizMode, String quizBankId, boolean forceRestart,
            String chapterFilter) {
        if (!QuizMode.isValid(quizMode)) {
            return;
        }
        state.postValue(QuizUiState.LOADING);
        diskIO.execute(() -> {
            try {
                // shortcut 直达时 bankId 为空：回退到当前激活题库
                String effectiveBankId = quizBankId == null || quizBankId.isEmpty()
                        ? progressRepository.getActiveBankId()
                        : quizBankId;

                // 错题重练入口显式开新一轮：丢弃旧的同模式会话
                if (forceRestart) {
                    progressRepository.clearSession(effectiveBankId, quizMode, chapterFilter);
                }

                // 0. 恢复上次未完成的会话（退出时的题目顺序与位置）；题目已失效则清除重来
                ProgressRepository.QuizSession saved = progressRepository.loadSession(
                        effectiveBankId, quizMode, chapterFilter);
                if (saved != null) {
                    if (restoreSavedSession(quizMode, effectiveBankId, saved, chapterFilter)) {
                        return;
                    }
                    progressRepository.clearSession(effectiveBankId, quizMode, chapterFilter);
                }

                // 1. 取题目 ID 序列（Java 端洗牌 / 加权抽样 / 错题过滤）
                // 顺序练习全部作答完成后按产品规则自动升级为权重优先
                String effectiveMode = quizMode;
                QuestionSequence sequence;
                switch (quizMode) {
                    case QuizMode.WEIGHTED:
                        sequence = quizRepository.startWeightedQuiz(effectiveBankId, chapterFilter);
                        break;
                    case QuizMode.WRONG:
                        sequence = quizRepository.startWrongQuiz(effectiveBankId, chapterFilter);
                        break;
                    case QuizMode.SEQUENTIAL:
                    default:
                        sequence = quizRepository.startSequentialQuiz(effectiveBankId, chapterFilter);
                        if (sequence.allSequentialDone) {
                            effectiveMode = QuizMode.WEIGHTED;
                            sequence = quizRepository.startWeightedQuiz(effectiveBankId, chapterFilter);
                        }
                        break;
                }
                List<String> ids = sequence.questionIds;
                String reason = reasonText(sequence.reasonCode);

                if (ids.isEmpty()) {
                    mode = effectiveMode;
                    bankId = effectiveBankId;
                    chapter = chapterFilter;
                    questionIds = Collections.emptyList();
                    questionsById = Collections.emptyMap();
                    currentIndex = 0;
                    roundResults.clear();
                    roundExpected.clear();
                    state.postValue(QuizUiState.empty(reason, effectiveMode));
                    return;
                }

                // 2. 装配会话（题目详情/位置/本轮结果）
                if (applySession(effectiveMode, effectiveBankId, ids, sequence.startIndex, null,
                        chapterFilter)) {
                    // 新会话开档：题目序列只在此时写一次，后续判答只做 O(1) 更新
                    progressRepository.startSession(effectiveBankId, effectiveMode, chapterFilter,
                            ids, sequence.startIndex);
                }
            } catch (Throwable t) {
                state.postValue(QuizUiState.empty(
                        appContext.getString(R.string.load_failed_format, msg(t)), ""));
            }
        });
    }

    /**
     * 恢复上次未完成的会话。
     * 题目详情必须全部可加载（题库删除/导入导致 ids 失效时返回 false，由调用方清档重来）。
     * 顺序练习会话还必须与当前章节的完整题目序列一致，不一致时按「第一道未作答题目」重新开档。
     *
     * @return true=恢复成功；false=会话已失效
     */
    private boolean restoreSavedSession(String quizMode, String effectiveBankId,
            ProgressRepository.QuizSession saved, String chapterFilter) {
        if (QuizMode.SEQUENTIAL.equals(quizMode)) {
            List<String> currentIds =
                    quizRepository.sequentialQuestionIds(effectiveBankId, chapterFilter);
            if (!currentIds.equals(saved.ids)) {
                return false;
            }
        }
        return applySession(quizMode, effectiveBankId, saved.ids, saved.index, saved.results,
                chapterFilter);
    }

    /**
     * 会话装配：题目详情 + 位置 + 本轮对错，随后渲染。
     *
     * @param restoredResults 恢复时带入的本轮对错；新开会话传 null
     * @return true=装配成功；false=ids 中有题目已失效（被删/题库变化）
     */
    private boolean applySession(String quizMode, String effectiveBankId, List<String> ids,
            int index, Map<String, Boolean> restoredResults, String chapterFilter) {
        Map<String, QuestionEntity> qMap = buildQuestionMap(effectiveBankId, ids);
        if (qMap.size() != ids.size()) {
            return false;
        }

        mode = quizMode;
        bankId = effectiveBankId;
        chapter = chapterFilter;
        questionIds = ids;
        questionsById = qMap;
        currentIndex = index;
        roundResults.clear();
        roundExpected.clear();
        if (restoredResults != null) {
            roundResults.putAll(restoredResults);
        }
        resetAnswerState();
        rebuildState();
        return true;
    }

    /** 按当前题库与 ids 顺序加载题目并建 id→实体映射 */
    private Map<String, QuestionEntity> buildQuestionMap(String bankId, List<String> ids) {
        List<QuestionEntity> questions = questionRepository.loadQuestionsByIds(bankId, ids);
        Map<String, QuestionEntity> qMap = new LinkedHashMap<>();
        for (QuestionEntity q : questions) {
            qMap.put(q.id, q);
        }
        return qMap;
    }

    // ===== 答题交互 =====

    /**
     * 选择/取消选项（对应 selectOption）：main 线程即时响应。
     * single/judge → 直接覆盖；multiple → toggle（排序去重 join）。
     */
    public void selectOption(int idx) {
        if (submitted) {
            return;
        }
        QuizUiState s = state.getValue();
        if (s == null || s.phase != QuizUiState.PHASE_QUESTION || s.displayOptions == null
                || idx < 0 || idx >= s.displayOptions.size()) {
            return;
        }
        String value = s.displayOptions.get(idx).label;
        QuestionEntity q = currentQuestion();
        if (q == null) {
            return;
        }
        if (!"multiple".equals(q.type)) {
            userAnswer = value;
        } else {
            List<String> arr = OptionOrder.splitMulti(userAnswer);
            if (arr.contains(value)) {
                arr.remove(value);
            } else {
                arr.add(value);
            }
            Collections.sort(arr);
            userAnswer = arr.isEmpty() ? null : String.join(",", arr);
        }
        rebuildState();
    }

    /**
     * 提交答案（对应 submitAnswer）：先 main 线程锁定 UI，再 IO 线程提交落盘。
     * judge 题 payload 转 Boolean（A→true / B→false）。
     */
    public void submit() {
        if (submitted || !canSubmit()) {
            return;
        }
        QuestionEntity q = currentQuestion();
        QuizUiState s = state.getValue();
        if (q == null || s == null) {
            return;
        }
        submitted = true; // 立即锁定选项，防重复提交
        // 展示字母 → 题库原始字母（选项乱序后必须还原，否则判分坐标系错位）
        String originalAnswer = toOriginalAnswer(q, userAnswer);
        String payload = "judge".equals(q.type)
                ? ("A".equals(originalAnswer) ? "true" : "false")
                : originalAnswer;
        final String qId = q.id;
        final String m = mode;
        final String ch = chapter;
        final int timeSpent = (int) Math.max(0, questionElapsedMs() / 1000);
        diskIO.execute(() -> {
            try {
                SubmitResult result = quizRepository.submitAnswer(
                        bankId, qId, payload, m, timeSpent);
                resultCorrect = result.correct;
                roundResults.put(qId, result.correct);
                roundExpected.put(qId, result.expected);

                // 持久化会话：位置与单题结果各自 O(1) 落盘
                int nextIndex = currentIndex + 1;
                if (nextIndex >= questionIds.size()) {
                    progressRepository.clearSession(bankId, m, ch);
                } else {
                    progressRepository.recordSessionAnswer(bankId, m, ch, qId,
                            result.correct, nextIndex);
                }
            } catch (Throwable t) {
                // 提交/持久化失败 → 解锁重试
                submitted = false;
                rebuildState();
                return;
            }

            rebuildState();
        });
    }

    /** 下一题（对应 advanceNext）：纯内存推进，最后一题 → 完成态 */
    public void next() {
        if (!submitted) {
            return;
        }
        if (currentIndex >= questionIds.size() - 1) {
            currentIndex = questionIds.size();
            resetAnswerState();
            rebuildState();

            return;
        }
        currentIndex++;
        resetAnswerState();
        rebuildState();
    }

    // ===== 派生与工具 =====

    private QuestionEntity currentQuestion() {
        if (currentIndex < 0 || currentIndex >= questionIds.size()) {
            return null;
        }
        return questionsById.get(questionIds.get(currentIndex));
    }

    private boolean canSubmit() {
        if (userAnswer == null || userAnswer.isEmpty()) {
            return false;
        }
        QuestionEntity q = currentQuestion();
        // 多选题至少选 2 个选项才允许提交
        if (q != null && "multiple".equals(q.type)) {
            return OptionOrder.splitMulti(userAnswer).size() >= 2;
        }
        return true;
    }

    private void resetAnswerState() {
        userAnswer = null;
        submitted = false;
        resultCorrect = false;
        questionActiveMs = 0L;
        timerRunningSince = pageForeground ? SystemClock.elapsedRealtime() : -1L;
    }

    /** 答题页进入前台：从当前时刻继续累计本题耗时（应用切回前台时不应包含后台时间）。 */
    public void onPageForeground() {
        pageForeground = true;
        if (timerRunningSince < 0) {
            timerRunningSince = SystemClock.elapsedRealtime();
        }
    }

    /** 答题页退到后台：把已累计的前台时长落账并暂停计时。 */
    public void onPageBackground() {
        pageForeground = false;
        if (timerRunningSince >= 0) {
            questionActiveMs += Math.max(0, SystemClock.elapsedRealtime() - timerRunningSince);
            timerRunningSince = -1L;
        }
    }

    /** 本题已在前台停留的毫秒数：累计时长 + 当前这段未落账的前台时长。 */
    private long questionElapsedMs() {
        long elapsed = questionActiveMs;
        if (timerRunningSince >= 0) {
            elapsed += Math.max(0, SystemClock.elapsedRealtime() - timerRunningSince);
        }
        return elapsed;
    }

    /** 重建不可变 UI 快照（所有派生值一次算齐） */
    private void rebuildState() {
        List<QuestionEntity> list = new ArrayList<>(questionIds.size());
        for (String id : questionIds) {
            QuestionEntity q = questionsById.get(id);
            if (q != null) {
                list.add(q);
            }
        }
        int total = list.size();
        int correct = 0;
        for (Boolean v : roundResults.values()) {
            if (v) {
                correct++;
            }
        }
        // 本轮实际作答数：顺序练习可能从中途继续，正确率只按已作答题目计算
        int answered = roundResults.size();
        int wrongInRound = answered - correct;
        int accuracy = answered == 0 ? 0 : Math.round(correct * 100f / answered);

        QuestionEntity q = currentQuestion();
        QuizUiState s = new QuizUiState();
        if (q == null) {
            s.phase = total > 0 && currentIndex >= total
                    ? QuizUiState.PHASE_COMPLETE
                    : QuizUiState.PHASE_QUESTION;
        } else {
            s.phase = QuizUiState.PHASE_QUESTION;
        }
        s.mode = mode;
        s.total = total;
        s.index = currentIndex;
        s.correctCount = correct;
        s.wrongCount = wrongInRound;
        s.accuracyPercent = accuracy;
        s.wrongRoundCount = wrongInRound;
        s.userAnswer = userAnswer;
        s.submitted = submitted;
        s.resultCorrect = resultCorrect;
        s.canSubmit = canSubmit();
        if (q != null) {
            OptionOrder order = optionOrder(q);
            s.question = QuizUiState.QuestionUi.of(q);
            s.displayOptions = toDisplayOptions(order.items());
            s.expectedDisplay = order.formatAnswer(
                    q.type == null ? "single" : q.type, roundExpected.get(q.id));
            s.selectedIndexes = deriveSelectedIndexes(s.displayOptions, q.type, userAnswer);
        }
        state.postValue(s);
    }

    /**
     * 获取当前题的乱序选项（会话内缓存）：同一题在重渲染、提交还原、判色时
     * 必须使用同一份排列，否则展示与坐标系会错位。
     */
    private OptionOrder optionOrder(QuestionEntity q) {
        return optionOrdersById.computeIfAbsent(q.id, k -> "judge".equals(q.type)
                ? OptionOrder.judge(appContext.getString(R.string.judge_true),
                        appContext.getString(R.string.judge_false))
                : OptionOrder.shuffled(app.quiz.data.util.AnswerJudge.parseOptions(q.options),
                        OPTION_RNG));
    }

    private static List<QuizUiState.DisplayOption> toDisplayOptions(List<OptionOrder.Item> items) {
        List<QuizUiState.DisplayOption> out = new ArrayList<>(items.size());
        for (OptionOrder.Item item : items) {
            out.add(new QuizUiState.DisplayOption(item.label, item.text));
        }
        return out;
    }

    /** 选中项下标集合（由 userAnswer 字符串派生） */
    private static List<Integer> deriveSelectedIndexes(
            List<QuizUiState.DisplayOption> options, String type, String answer) {
        if (options == null || options.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> values;
        if ("multiple".equals(type)) {
            values = OptionOrder.splitMulti(answer);
        } else {
            values = answer == null ? Collections.emptyList()
                    : Collections.singletonList(answer);
        }
        List<Integer> out = new ArrayList<>();
        for (String v : values) {
            for (int i = 0; i < options.size(); i++) {
                if (options.get(i).label.equals(v)) {
                    out.add(i);
                    break;
                }
            }
        }
        return out;
    }

    /** 判断选项是否为正确答案（expected 为 SubmitResult 返回的原始存储答案）。 */
    public boolean isCorrectOption(QuizUiState s, int idx) {
        if (s == null || s.question == null || !s.submitted || s.displayOptions == null
                || idx < 0 || idx >= s.displayOptions.size()) {
            return false;
        }
        String qId = questionIds.get(Math.min(s.index, questionIds.size() - 1));
        String expected = roundExpected.get(qId);
        if (expected == null || expected.isEmpty()) {
            return false;
        }
        OptionOrder order = optionOrdersById.get(qId);
        if (order == null) {
            return false;
        }
        return order.isCorrectOption(s.question.type, expected, s.displayOptions.get(idx).label);
    }

    /** 展示字母答案 → 题库原始字母答案（single/judge 单值；multiple 逗号列表逐个映射后重排序） */
    private String toOriginalAnswer(QuestionEntity q, String displayAnswer) {
        if (displayAnswer == null || displayAnswer.isEmpty()) {
            return displayAnswer;
        }
        return optionOrder(q).toOriginalAnswer(q.type, displayAnswer);
    }

    /** 空题库/无错题原因码 → 用户可见文案。 */
    private String reasonText(String reasonCode) {
        if (reasonCode == null || reasonCode.isEmpty()) {
            return "";
        }
        switch (reasonCode) {
            case QuestionSequence.REASON_WRONG_NONE:
                return appContext.getString(R.string.wrong_empty_hint);
            case QuestionSequence.REASON_WRONG_CHAPTER_NONE:
                return appContext.getString(R.string.wrong_chapter_empty_hint);
            case QuestionSequence.REASON_WRONG_DATA_ERROR:
                return appContext.getString(R.string.wrong_data_error_hint);
            default:
                return "";
        }
    }

    private static String msg(Throwable t) {
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    // ===== UI 状态快照 =====

    /**
     * 不可变 UI 状态。phase 驱动三态渲染：
     * LOADING（转圈）/ QUESTION（题目卡）/ COMPLETE（完成页）/ EMPTY（错题为空等）。
     */
    public static final class QuizUiState {
        public static final int PHASE_IDLE = 0;
        public static final int PHASE_LOADING = 1;
        public static final int PHASE_QUESTION = 2;
        public static final int PHASE_COMPLETE = 3;
        public static final int PHASE_EMPTY = 4;

        public int phase = PHASE_QUESTION;
        public String mode = "";
        public int total;
        public int index;
        public int correctCount;
        public int wrongCount;
        public int accuracyPercent;
        public int wrongRoundCount;
        public QuestionUi question;
        public List<DisplayOption> displayOptions;
        public List<Integer> selectedIndexes = Collections.emptyList();
        public boolean submitted;
        public boolean resultCorrect;
        public boolean canSubmit;
        public String userAnswer;
        public String expectedDisplay = "";
        public String reason = "";

        public static final QuizUiState IDLE = new QuizUiState();

        public static final QuizUiState LOADING = new QuizUiState();

        static {
            IDLE.phase = PHASE_IDLE;
            LOADING.phase = PHASE_LOADING;
        }

        public static QuizUiState empty(String reasonText, String quizMode) {
            QuizUiState s = new QuizUiState();
            s.phase = PHASE_EMPTY;
            s.reason = reasonText == null ? "" : reasonText;
            s.mode = quizMode == null ? "" : quizMode;
            return s;
        }

        /** 展示选项：label 字母（徽标 + 作答值），text 正文 */
        public static final class DisplayOption {
            public final String label;
            public final String text;

            public DisplayOption(String label, String text) {
                this.label = label;
                this.text = text;
            }
        }

        /** 题目 UI 字段 */
        public static final class QuestionUi {
            public String id;
            public String content;
            public String type;
            public String category;
            public String imagePath;
            public String explain;

            static QuestionUi of(QuestionEntity q) {
                QuestionUi ui = new QuestionUi();
                ui.id = q.id;
                ui.content = q.content;
                ui.type = q.type == null ? "single" : q.type;
                ui.category = q.category == null ? "" : q.category;
                ui.imagePath = q.imagePath;
                ui.explain = q.explain == null ? "" : q.explain;
                return ui;
            }
        }
    }
}

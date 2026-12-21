package app.quiz.memorize;

import android.content.Context;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import app.quiz.R;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.di.DiskIO;
import app.quiz.data.repository.HybridSearchRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

import javax.inject.Inject;

import dagger.hilt.android.lifecycle.HiltViewModel;
import dagger.hilt.android.qualifiers.ApplicationContext;
import app.quiz.data.repository.ProgressRepository;

/**
 * 背题记忆 ViewModel：加载题库全部题目 + 轻量混合检索。
 * 题库切换/搜索即查询（由 Fragment 做 300ms 防抖）。
 */
@HiltViewModel
public class MemorizeViewModel extends ViewModel {

    /** 渲染条目：题目 + 已解析选项文本列表 */
    public final class Item {
        public final QuestionEntity question;
        public final List<String> options = new ArrayList<>();
        public final List<Integer> correctIndexes = new ArrayList<>();

        public Item(QuestionEntity q) {
            this.question = q;
            parseOptions(q);
        }

        private void parseOptions(QuestionEntity q) {
            String type = q.type == null ? "single" : q.type;
            // 判断题：固定「正确/错误」两个选项（与答题页 buildDisplayOptions 一致）
            if ("judge".equals(type)) {
                options.add(appContext.getString(R.string.judge_true));
                options.add(appContext.getString(R.string.judge_false));
                String a = q.answer == null ? "" : q.answer.trim();
                correctIndexes.add("true".equalsIgnoreCase(a) || "1".equals(a) ? 0 : 1);
                return;
            }
            try {
                JsonArray arr = JsonParser.parseString(q.options == null ? "[]" : q.options).getAsJsonArray();
                for (int i = 0; i < arr.size(); i++)
                    options.add(arr.get(i).isJsonNull() ? "" : arr.get(i).getAsString());
            } catch (Throwable ignored) {
            }
            // 正确答案：存储为选项字母（single="A"；multiple="A,B,D"），映射为下标
            String a = q.answer == null ? "" : q.answer.trim().toUpperCase(Locale.ROOT);
            for (String part : a.split(",")) {
                String t = part.trim();
                if (t.isEmpty())
                    continue;
                int idx = t.charAt(0) - 'A';
                if (idx >= 0 && idx < options.size())
                    correctIndexes.add(idx);
            }
        }
    }

    private final QuestionRepository questionRepository;
    private final app.quiz.data.repository.ProgressRepository progressRepository;
    private final HybridSearchRepository hybridSearchRepository;
    private final Executor io;
    private final Context appContext;

    private final MutableLiveData<Boolean> loading = new MutableLiveData<>(Boolean.FALSE);
    private final MutableLiveData<List<Item>> items = new MutableLiveData<>(new ArrayList<>());

    private volatile String currentBankId = "";
    private volatile String lastQuery = "";
    /** 当前列表对应的搜索词（空串=全量列表），供 UI 高亮与计数文案使用。 */
    private volatile String activeQuery = "";
    private volatile List<Item> allItems = new ArrayList<>();
    /** 查询代次：加载/搜索相互覆盖时，仅最新一次的结果可以回写 UI。 */
    private volatile int querySeq = 0;

    @Inject
    public MemorizeViewModel(QuestionRepository questionRepository,
            app.quiz.data.repository.ProgressRepository progressRepository,
            HybridSearchRepository hybridSearchRepository, @DiskIO Executor io,
            @ApplicationContext Context appContext) {
        this.questionRepository = questionRepository;
        this.progressRepository = progressRepository;
        this.hybridSearchRepository = hybridSearchRepository;
        this.io = io;
        this.appContext = appContext;
    }

    public LiveData<Boolean> getLoading() {
        return loading;
    }

    public LiveData<List<Item>> getItems() {
        return items;
    }

    /** load 实际使用的题库 ID；shortcut 空 bankId 回退激活题库后，供页面恢复阅读锚点。 */
    public String getCurrentBankId() {
        return currentBankId;
    }

    /** 当前列表对应的搜索词；空串表示全量列表。 */
    public String getActiveQuery() {
        return activeQuery;
    }

    /** 进入页面/切换题库：全量加载（bankId 为空时回退到当前激活题库，shortcut 直达场景） */
    public void load(String bankId) {
        final int seq = ++querySeq;
        loading.setValue(Boolean.TRUE);
        io.execute(() -> {
            String effective = bankId == null || bankId.isEmpty()
                    ? progressRepository.getActiveBankId()
                    : bankId;
            if (effective.isEmpty()) {
                allItems = new ArrayList<>();
                if (seq == querySeq) {
                    items.postValue(allItems);
                    loading.postValue(Boolean.FALSE);
                }
                return;
            }
            currentBankId = effective;
            lastQuery = "";
            activeQuery = "";
            List<QuestionEntity> qs = questionRepository.loadQuestionsByBank(effective);
            allItems = toItems(qs);
            if (seq != querySeq)
                return;
            items.postValue(allItems);
            loading.postValue(Boolean.FALSE);
        });
    }

    /**
     * 搜索（空关键词恢复全量；查询由 Fragment 300ms Handler 防抖后调用）。
     * 使用 FTS5 自定义切分 + bigram 模糊的轻量混合检索。
     *
     * 注意：搜索期间不切换 loading —— 全屏 spinner 会在连续输入时反复闪烁，
     * 且清空列表造成视觉跳动。保留旧结果直到新结果就绪，输入体验更平滑。
     */
    public void search(String raw) {
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) {
            if (lastQuery.isEmpty() && activeQuery.isEmpty())
                return;
            lastQuery = "";
            activeQuery = "";
            querySeq++;
            items.setValue(allItems);
            return;
        }
        if (q.equals(lastQuery))
            return;
        lastQuery = q;
        final int seq = ++querySeq;
        io.execute(() -> {
            List<QuestionEntity> out = hybridSearchRepository.search(currentBankId, q);
            // 输入变化很快时，旧查询可能后完成：丢弃过期结果，避免覆盖最新搜索
            if (seq != querySeq)
                return;
            List<Item> result = toItems(out);
            activeQuery = q;
            items.postValue(result);
        });
    }

    private List<Item> toItems(List<QuestionEntity> qs) {
        List<Item> list = new ArrayList<>(qs.size());
        for (QuestionEntity q : qs)
            list.add(new Item(q));
        return list;
    }
}

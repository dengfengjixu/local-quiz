package app.quiz.data.util;

import android.icu.text.Transliterator;
import android.os.Build;
import android.util.Log;

import app.quiz.data.entity.QuestionEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 题库拼音索引（系统 ICU Han-Latin 转写，无第三方依赖）。
 * 按题库懒构建，只缓存最近 1 个题库的全拼/首字母以控内存；导入/清库/删除时调用
 * {@link #invalidate(String)} 失效；ICU 不可用或 JVM 单测环境静默降级为空结果。
 */
public final class PinyinSearchIndex {
    private static final String TAG = "PinyinSearchIndex";

    /** 全拼 / 首字母索引候选，按优先级尝试（部分 ROM 可能裁剪 Han-Latin 数据）。 */
    private static final String[] TRANSLITERATOR_IDS = {
            "Han-Latin; Latin-ASCII",
            "Han-Latin/Names; Latin-ASCII",
            "Any-Latin; Latin-ASCII",
    };

    /** 单题参与转写的最长字符数，避免超长选项把首次构建拖慢。 */
    private static final int MAX_TEXT_LENGTH = 600;
    /** 首字母「包含」匹配的最短长度，更短会命中大量无关题。 */
    private static final int MIN_INITIALS_CONTAINS = 3;

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, BankIndex> CACHE =
            new LinkedHashMap<String, BankIndex>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, BankIndex> eldest) {
                    return size() > 1;
                }
            };

    private static Transliterator transliterator;
    private static boolean transliteratorResolved;

    private PinyinSearchIndex() {
    }

    /** 题库题目加载器：仅在索引缺失时调用，由调用方决定按题库还是全库加载。 */
    public interface BankLoader {
        List<QuestionEntity> load();
    }

    /** 失效单个题库的拼音索引。 */
    public static void invalidate(String bankId) {
        synchronized (LOCK) {
            CACHE.remove(bankId == null ? "" : bankId);
        }
    }

    /** 失效全部拼音索引。 */
    public static void invalidateAll() {
        synchronized (LOCK) {
            CACHE.clear();
        }
    }

    /** 按拼音检索，返回按匹配层级排序的题目 ID（不截断）；非纯字母查询返回空列表。 */
    public static List<String> search(String bankId, String rawQuery, BankLoader loader) {
        String query = SearchTokenizer.normalizePinyinQuery(rawQuery);
        if (query == null)
            return new ArrayList<>();
        BankIndex index = entry(bankId == null ? "" : bankId, loader);
        if (index == null)
            return new ArrayList<>();

        List<List<String>> buckets = new ArrayList<>(4);
        for (int i = 0; i < 4; i++)
            buckets.add(new ArrayList<>());
        for (int i = 0; i < index.ids.length; i++) {
            int tier = matchTier(index.full[i], index.initials[i], query);
            if (tier >= 0)
                buckets.get(tier).add(index.ids[i]);
        }
        List<String> out = new ArrayList<>();
        for (List<String> bucket : buckets)
            out.addAll(bucket);
        return out;
    }

    /** 匹配层级：0=全拼前缀，1=全拼包含，2=首字母前缀，3=首字母包含（≥3 位）；-1 不命中。 */
    static int matchTier(String full, String initials, String query) {
        if (full == null || query == null || query.isEmpty())
            return -1;
        if (full.startsWith(query))
            return 0;
        if (full.contains(query))
            return 1;
        if (initials == null || initials.isEmpty())
            return -1;
        if (initials.startsWith(query))
            return 2;
        if (query.length() >= MIN_INITIALS_CONTAINS && initials.contains(query))
            return 3;
        return -1;
    }

    private static BankIndex entry(String bankId, BankLoader loader) {
        synchronized (LOCK) {
            BankIndex cached = CACHE.get(bankId);
            if (cached != null)
                return cached;
            if (loader == null)
                return null;
            List<QuestionEntity> questions;
            try {
                questions = loader.load();
            } catch (Throwable t) {
                Log.w(TAG, "load bank failed: " + t.getMessage());
                return null;
            }
            if (questions == null || questions.isEmpty())
                return null;
            BankIndex built = build(questions);
            if (built != null)
                CACHE.put(bankId, built);
            return built;
        }
    }

    private static BankIndex build(List<QuestionEntity> questions) {
        Transliterator t = transliterator();
        if (t == null)
            return null;

        int size = questions.size();
        String[] ids = new String[size];
        String[] full = new String[size];
        String[] initials = new String[size];
        StringBuilder fullBuf = new StringBuilder(256);
        StringBuilder initialsBuf = new StringBuilder(64);
        for (int i = 0; i < size; i++) {
            QuestionEntity q = questions.get(i);
            ids[i] = q.id;
            fullBuf.setLength(0);
            initialsBuf.setLength(0);
            String text = buildText(q);
            if (!text.isEmpty())
                appendLatin(t, text, fullBuf, initialsBuf);
            full[i] = fullBuf.toString();
            initials[i] = initialsBuf.toString();
        }
        return new BankIndex(ids, full, initials);
    }

    /** 参与拼音索引的文本：题干 + 选项 + 分类（截断到上限，控制首次构建耗时）。 */
    private static String buildText(QuestionEntity q) {
        StringBuilder sb = new StringBuilder(256);
        if (q.content != null)
            sb.append(q.content);
        if (q.options != null && sb.length() < MAX_TEXT_LENGTH)
            sb.append(' ').append(q.options);
        if (q.category != null && sb.length() < MAX_TEXT_LENGTH)
            sb.append(' ').append(q.category);
        if (sb.length() > MAX_TEXT_LENGTH)
            sb.setLength(MAX_TEXT_LENGTH);
        return sb.toString();
    }

    /** Han-Latin 输出音节+空格，按非字母数字切分后拼接全拼与首字母。 */
    private static void appendLatin(Transliterator t, String text,
            StringBuilder full, StringBuilder initials) {
        // Transliterator#transliterate 为 API 29；低版本不构建拼音索引（t 仅可能来自 API 29+ 解析）
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
            return;
        String latin;
        try {
            latin = t.transliterate(text);
        } catch (Throwable e) {
            return;
        }
        if (latin == null || latin.isEmpty())
            return;
        StringBuilder word = new StringBuilder(12);
        for (int i = 0; i < latin.length(); i++) {
            char c = Character.toLowerCase(latin.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                word.append(c);
            } else {
                flush(word, full, initials);
            }
        }
        flush(word, full, initials);
    }

    private static void flush(StringBuilder word, StringBuilder full, StringBuilder initials) {
        if (word.length() == 0)
            return;
        full.append(word);
        initials.append(word.charAt(0));
        word.setLength(0);
    }

    private static Transliterator transliterator() {
        if (!transliteratorResolved) {
            transliteratorResolved = true;
            // Transliterator#getInstance 为 API 29；低版本直接禁用，避免依赖 NoSuchMethodError 兜底
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                Log.i(TAG, "pinyin index requires API 29+, disabled on this device");
                return null;
            }
            for (String id : TRANSLITERATOR_IDS) {
                try {
                    Transliterator t = Transliterator.getInstance(id);
                    if (t != null) {
                        transliterator = t;
                        break;
                    }
                } catch (Throwable ignored) {
                    // 该 ROM 未内置对应转换器，继续尝试下一个
                }
            }
            if (transliterator == null)
                Log.w(TAG, "ICU transliterator unavailable, pinyin search disabled");
        }
        return transliterator;
    }

    /** 单题库拼音索引，三个数组一一对应。 */
    private static final class BankIndex {
        final String[] ids;
        final String[] full;
        final String[] initials;

        BankIndex(String[] ids, String[] full, String[] initials) {
            this.ids = ids;
            this.full = full;
            this.initials = initials;
        }
    }
}

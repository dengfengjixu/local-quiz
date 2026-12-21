package app.quiz.data.repository;

import app.quiz.data.entity.QuestionEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 轻量混合检索：不引入 embedding 模型，零额外体积。
 *
 * 三个召回通道：
 * 1. 关键词通道（FTS5 + 自定义 CJK 切分，由 QuestionRepository 提供），
 *    再按「短语 > 题干 > 分类 > 选项」启发式重排；
 * 2. bigram 模糊通道：关键词结果过少时启用，对题库题目计算查询的字符二元组
 *    Dice 相似度，兜底漏字 / 词序变化 / 轻微错别字；
 * 3. 两路结果用加权 RRF 融合（k=60），只依赖排名，无需归一化分数量纲。
 */
public final class HybridSearchRepository {

    private static final int RRF_K = 60;
    private static final double LEXICAL_WEIGHT = 0.7;
    private static final double FUZZY_WEIGHT = 0.3;
    /** 关键词命中数低于该阈值时，追加 bigram 模糊通道 */
    private static final int FUZZY_TRIGGER = 10;
    private static final int FUZZY_TOP_K = 50;
    private static final double MIN_FUZZY_SCORE = 0.3;
    /** 只保留与最高分相差不超过该值的模糊候选，避免长尾噪声 */
    private static final double FUZZY_SCORE_MARGIN = 0.15;

    private final QuestionRepository questionRepository;

    public HybridSearchRepository(QuestionRepository questionRepository) {
        this.questionRepository = questionRepository;
    }

    /**
     * 混合搜索；关键词结果不足时自动追加 bigram 模糊召回。
     * 必须在后台线程调用。
     */
    public List<QuestionEntity> search(String bankId, String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty())
            return Collections.emptyList();

        List<QuestionEntity> lexical = rankLexical(questionRepository.searchQuestions(bankId, query), query);
        if (lexical.size() >= FUZZY_TRIGGER)
            return lexical;

        // 模糊通道只补充关键词未命中的题目
        Set<String> lexicalIds = new HashSet<>(lexical.size() * 2);
        for (QuestionEntity q : lexical)
            lexicalIds.add(q.id);

        List<FuzzyHit> fuzzy = fuzzyRecall(bankId, query, lexicalIds);
        if (fuzzy.isEmpty())
            return lexical;

        Map<String, Double> fused = new HashMap<>();
        for (int i = 0; i < lexical.size(); i++)
            fused.merge(lexical.get(i).id, LEXICAL_WEIGHT / (RRF_K + i + 1.0), Double::sum);
        for (int i = 0; i < fuzzy.size(); i++)
            fused.merge(fuzzy.get(i).id, FUZZY_WEIGHT / (RRF_K + i + 1.0), Double::sum);

        List<Map.Entry<String, Double>> ranked = new ArrayList<>(fused.entrySet());
        ranked.sort(Map.Entry.<String, Double>comparingByValue().reversed());

        List<String> ids = new ArrayList<>(ranked.size());
        for (Map.Entry<String, Double> entry : ranked)
            ids.add(entry.getKey());

        boolean allBanks = bankId == null || bankId.isEmpty();
        List<QuestionEntity> loaded = allBanks
                ? questionRepository.loadQuestionsByIdsAcrossBanks(ids)
                : questionRepository.loadQuestionsByIds(bankId, ids);
        Map<String, QuestionEntity> byId = new HashMap<>(loaded.size() * 2);
        for (QuestionEntity q : loaded)
            byId.put(q.id, q);

        List<QuestionEntity> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            QuestionEntity q = byId.get(id);
            if (q != null)
                out.add(q);
        }
        return out;
    }

    /**
     * bigram 模糊召回：对当前题库题目计算查询的字符二元组 Dice 相似度。
     * 仅在关键词结果稀缺时调用，因此无需缓存，直接全量扫描。
     */
    private List<FuzzyHit> fuzzyRecall(String bankId, String query, Set<String> excludeIds) {
        String normalizedQuery = normalize(query);
        if (normalizedQuery.length() < 2)
            return new ArrayList<>();
        Set<String> queryGrams = bigrams(normalizedQuery);
        if (queryGrams.isEmpty())
            return new ArrayList<>();

        List<QuestionEntity> bank = bankId == null || bankId.isEmpty()
                ? questionRepository.loadAllQuestions()
                : questionRepository.loadQuestionsByBank(bankId);
        if (bank == null || bank.isEmpty())
            return new ArrayList<>();

        List<FuzzyHit> hits = new ArrayList<>();
        for (QuestionEntity q : bank) {
            if (excludeIds.contains(q.id))
                continue;
            String text = normalize(q.content) + normalize(q.options) + normalize(q.category);
            if (text.isEmpty())
                continue;
            Set<String> docGrams = bigrams(text);
            if (docGrams.isEmpty())
                continue;
            int intersection = 0;
            for (String gram : queryGrams) {
                if (docGrams.contains(gram))
                    intersection++;
            }
            double score = 2.0 * intersection / (queryGrams.size() + docGrams.size());
            if (score >= MIN_FUZZY_SCORE)
                hits.add(new FuzzyHit(q.id, score));
        }
        if (hits.isEmpty())
            return hits;

        hits.sort((a, b) -> Double.compare(b.score, a.score));
        double floor = hits.get(0).score - FUZZY_SCORE_MARGIN;
        List<FuzzyHit> filtered = new ArrayList<>(Math.min(FUZZY_TOP_K, hits.size()));
        for (FuzzyHit hit : hits) {
            if (hit.score < floor || filtered.size() >= FUZZY_TOP_K)
                break;
            filtered.add(hit);
        }
        return filtered;
    }

    /** 将关键词命中结果按“短语/题干/分类/选项”优先级稳定排序。 */
    private static List<QuestionEntity> rankLexical(List<QuestionEntity> input, String query) {
        if (input == null || input.isEmpty())
            return new ArrayList<>();
        List<String> tokens = splitTokens(query);
        String full = query.toLowerCase(Locale.ROOT);

        List<QuestionEntity> list = new ArrayList<>(input);
        Map<String, Double> scores = new HashMap<>(list.size() * 2);
        for (QuestionEntity q : list)
            scores.put(q.id, lexicalScore(q, full, tokens));
        list.sort(Comparator.comparingDouble((QuestionEntity q) ->
                scores.getOrDefault(q.id, 0.0)).reversed());

        // 同一 ID 只保留一次（防御 raw SQL UNION 之外的重复）
        Set<String> seen = new HashSet<>(list.size() * 2);
        List<QuestionEntity> deduped = new ArrayList<>(list.size());
        for (QuestionEntity q : list) {
            if (seen.add(q.id))
                deduped.add(q);
        }
        return deduped;
    }

    private static double lexicalScore(QuestionEntity q, String full, List<String> tokens) {
        String content = q.content == null ? "" : q.content.toLowerCase(Locale.ROOT);
        String options = q.options == null ? "" : q.options.toLowerCase(Locale.ROOT);
        String category = q.category == null ? "" : q.category.toLowerCase(Locale.ROOT);

        double score = 0;
        if (content.contains(full))
            score += 100;
        if (content.startsWith(full))
            score += 40;
        for (String token : tokens) {
            if (content.contains(token))
                score += 12;
            if (category.contains(token))
                score += 6;
            if (options.contains(token))
                score += 3;
        }
        score += 10.0 / (1.0 + content.length() / 80.0);
        return score;
    }

    /** 归一化：小写并只保留字母/数字，供 bigram 相似度使用。 */
    private static String normalize(String s) {
        if (s == null || s.isEmpty())
            return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c))
                sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** 字符二元组集合；单字符文本退化为单元素集合。 */
    private static Set<String> bigrams(String s) {
        Set<String> grams = new HashSet<>();
        if (s.length() == 1) {
            grams.add(s);
            return grams;
        }
        for (int i = 0; i + 2 <= s.length(); i++)
            grams.add(s.substring(i, i + 2));
        return grams;
    }

    private static List<String> splitTokens(String query) {
        String[] parts = query.toLowerCase(Locale.ROOT).split("\\s+");
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part != null && !part.isEmpty())
                tokens.add(part);
            if (tokens.size() >= 8)
                break;
        }
        return tokens;
    }

    private static final class FuzzyHit {
        final String id;
        final double score;

        FuzzyHit(String id, double score) {
            this.id = id;
            this.score = score;
        }
    }
}

package app.quiz.data.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 搜索同义词 / 异形词词典（零依赖，内置通用刷题高频词表）。
 *
 * 本应用支持任意题库导入，词典刻意与具体学科解耦，只收录刷题场景里
 * 可以互换的通用表述：
 * - 提问句式：下列 / 以下 / 下述、上述 / 前述；
 * - 题干用语：说法 / 表述 / 陈述、正确性描述（不正确 / 错误 / 有误，不包括 / 不包含 / 不属于）；
 * - 通用概念词：定义 / 概念 / 含义、分类 / 类别 / 类型、特征 / 特点 / 特性；
 * - 异形词：其它 / 其他、图象 / 图像、帐户 / 账户、试验 / 实验。
 *
 * 扩展方式为「查询改写」：查询中每出现一个词典词，生成把该处替换为等价说法的候选查询；
 * 原查询始终排在最前，改写结果只做补充召回，避免语义漂移压低精确率。
 */
public final class SearchSynonyms {

    /** 单次查询最多改写的候选数（含原查询），控制 SQL 次数与响应时延。 */
    private static final int MAX_VARIANTS = 6;

    /** 等价说法分组：组内任意一个词都可替换为组内其他词。 */
    private static final String[][] GROUPS = {
            { "下列", "以下", "下述", "如下" },
            { "上述", "以上", "前述" },
            { "说法", "表述", "陈述" },
            { "不正确", "错误", "有误" },
            { "不包括", "不包含", "不属于" },
            { "包括", "包含", "含有" },
            { "依据", "根据", "按照", "依照" },
            { "应当", "应该" },
            { "必须", "务必" },
            { "禁止", "不得", "严禁" },
            { "可以", "允许" },
            { "定义", "概念", "含义" },
            { "分类", "类别", "类型" },
            { "特征", "特点", "特性" },
            { "性质", "属性" },
            { "原因", "成因", "起因" },
            { "结果", "后果" },
            { "目的", "目标" },
            { "方法", "方式", "途径" },
            { "条件", "前提" },
            { "措施", "对策", "办法" },
            { "优点", "优势", "长处" },
            { "缺点", "不足", "劣势" },
            { "区别", "差异" },
            { "相同", "一致" },
            { "数量", "数目", "个数" },
            { "例如", "比如", "譬如" },
            { "其它", "其他" },
            { "图象", "图像" },
            { "帐户", "账户" },
            { "试验", "实验" },
            { "摩擦", "磨擦" },
    };

    private SearchSynonyms() {
    }

    /**
     * 查询改写：返回「原查询 + 逐个同义词替换后的候选查询」。
     *
     * 采用「一次只替换一处」而不是全组合，避免候选数量爆炸；
     * 候选总数受 {@link #MAX_VARIANTS} 限制，原查询始终位于首位。
     */
    public static List<String> rewriteQueries(String rawQuery) {
        List<String> out = new ArrayList<>(MAX_VARIANTS);
        if (rawQuery == null || rawQuery.trim().isEmpty())
            return out;
        out.add(rawQuery);
        for (String[] group : GROUPS) {
            if (out.size() >= MAX_VARIANTS)
                break;
            // 组内任一说法出现在查询中，就替换为组内其他说法
            for (String word : group) {
                int index = rawQuery.indexOf(word);
                if (index < 0)
                    continue;
                out.addAll(replaceAt(rawQuery, index, word, group, out));
                break;
            }
        }
        return out;
    }

    /** 在命中位置生成替换候选取代写法，去重并遵守候选上限。 */
    private static List<String> replaceAt(String query, int index, String word,
            String[] group, List<String> existing) {
        List<String> variants = new ArrayList<>(group.length);
        for (String alias : group) {
            if (variants.size() + existing.size() >= MAX_VARIANTS)
                break;
            if (alias.equals(word))
                continue;
            String variant = query.substring(0, index) + alias + query.substring(index + word.length());
            if (!existing.contains(variant) && !variants.contains(variant))
                variants.add(variant);
        }
        return variants.isEmpty() ? Collections.emptyList() : variants;
    }
}

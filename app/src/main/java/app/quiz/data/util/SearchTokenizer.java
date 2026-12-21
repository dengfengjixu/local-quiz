package app.quiz.data.util;

/**
 * FTS5 索引与查询共用的零依赖分词工具。
 *
 * unicode61 默认把连续 CJK 文本视为一个整词，无法命中词中片段。
 * 索引前将每个 CJK 码点拆成独立词元，其他文字仍由 unicode61 处理；
 * 查询使用相同规则，CJK 单字之间按 AND 组合，非 CJK 词保留前缀匹配。
 */
public final class SearchTokenizer {

    /** 拼音查询最短长度：单字母会把整库都命中。 */
    private static final int MIN_PINYIN_QUERY = 2;
    /** 拼音查询最长长度：超过后基本不可能是拼音输入。 */
    private static final int MAX_PINYIN_QUERY = 24;
    /** 限制 MATCH 表达式长度，避免超长输入产生过多词元。 */
    private static final int MAX_FTS_TERMS = 32;
    /** 限制参与 MATCH 的词元长度，避免异常长词拖慢 FTS5 解析。 */
    private static final int MAX_QUERY_CODE_POINTS = 256;
    private static final int MAX_TERM_CODE_POINTS = 64;

    private SearchTokenizer() {
    }

    /** 生成写入 questions.search_text 的规范化索引文本。 */
    public static String toSearchText(String... values) {
        if (values == null || values.length == 0)
            return "";
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty())
                continue;
            appendSpace(out);
            for (int i = 0; i < value.length(); ) {
                int cp = value.codePointAt(i);
                i += Character.charCount(cp);
                if (isCjk(cp)) {
                    appendSpace(out);
                    out.appendCodePoint(Character.toLowerCase(cp));
                    out.append(' ');
                } else if (Character.isWhitespace(cp)) {
                    appendSpace(out);
                } else if (!Character.isISOControl(cp)) {
                    out.appendCodePoint(Character.toLowerCase(cp));
                }
            }
        }
        return out.toString().trim();
    }

    /** 将用户输入转换为带引号的 FTS5 AND 表达式；无有效词元时返回空串。 */
    public static String toFtsQuery(String query) {
        String normalized = truncateCodePoints(toSearchText(query), MAX_QUERY_CODE_POINTS);
        if (normalized.isEmpty())
            return "";

        StringBuilder out = new StringBuilder(normalized.length() * 2);
        int terms = 0;
        int start = 0;
        for (int i = 0; i <= normalized.length(); i++) {
            if (i < normalized.length() && !Character.isWhitespace(normalized.charAt(i)))
                continue;
            if (start < i) {
                String token = truncateCodePoints(normalized.substring(start, i),
                        MAX_TERM_CODE_POINTS);
                if (hasSearchCharacter(token)) {
                    if (out.length() > 0)
                        out.append(" AND ");
                    out.append('"').append(token.replace("\"", "\"\"")).append('"');
                    if (!containsCjk(token))
                        out.append('*');
                    terms++;
                    if (terms >= MAX_FTS_TERMS)
                        break;
                }
            }
            start = i + 1;
        }
        return out.toString();
    }

    private static void appendSpace(StringBuilder out) {
        if (out.length() > 0 && out.charAt(out.length() - 1) != ' ')
            out.append(' ');
    }

    private static String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null || value.isEmpty())
            return "";
        int count = value.codePointCount(0, value.length());
        if (count <= maxCodePoints)
            return value;
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static boolean hasSearchCharacter(String value) {
        return value.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static boolean containsCjk(String value) {
        return value.codePoints().anyMatch(SearchTokenizer::isCjk);
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x3040 && cp <= 0x30FF)      // 日文假名
                || (cp >= 0x3400 && cp <= 0x4DBF)  // 扩展 A
                || (cp >= 0x4E00 && cp <= 0x9FFF)   // 基本汉字
                || (cp >= 0xAC00 && cp <= 0xD7AF)   // 韩文
                || (cp >= 0xF900 && cp <= 0xFAFF)   // 兼容汉字
                || (cp >= 0x20000 && cp <= 0x2FA1F); // 扩展 B+
    }

    /** 是否为纯 ASCII 字母查询（拼音或英文），用于决定是否走拼音索引通道。 */
    public static boolean isPinyinCandidate(String query) {
        if (query == null)
            return false;
        StringBuilder sb = new StringBuilder(query.length());
        for (int i = 0; i < query.length(); i++) {
            char c = Character.toLowerCase(query.charAt(i));
            if (c >= 'a' && c <= 'z') {
                sb.append(c);
            } else if (c == ' ' || c == '\t') {
                continue;
            } else {
                return false;
            }
        }
        return sb.length() >= MIN_PINYIN_QUERY && sb.length() <= MAX_PINYIN_QUERY;
    }

    /** 归一化拼音查询：小写并去掉空白，非纯字母返回 null。 */
    public static String normalizePinyinQuery(String query) {
        if (!isPinyinCandidate(query))
            return null;
        StringBuilder sb = new StringBuilder(query.length());
        for (int i = 0; i < query.length(); i++) {
            char c = Character.toLowerCase(query.charAt(i));
            if (c >= 'a' && c <= 'z')
                sb.append(c);
        }
        return sb.toString();
    }
}

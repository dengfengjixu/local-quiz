package app.quiz.data.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * BERT WordPiece 分词器，行为与 HuggingFace BertTokenizer 对齐：
 * 去控制字符 → 小写 + 去重音 → CJK 与标点逐字切分 → 贪心最长匹配 WordPiece。
 *
 * 仅在入库后的向量生成任务中使用，不在复习链路执行。
 */
public final class BertTokenizer {
    private static final String UNK_TOKEN = "[UNK]";
    private static final int MAX_CHARS_PER_WORD = 100;

    private final Map<String, Integer> vocab;
    private final int padId;
    private final int unkId;
    private final int clsId;
    private final int sepId;
    private final int maxLength;

    public BertTokenizer(List<String> vocabLines, int padId, int unkId, int clsId, int sepId,
            int maxLength) {
        this.vocab = new HashMap<>(Math.max(16, vocabLines.size() * 2));
        for (int i = 0; i < vocabLines.size(); i++) {
            this.vocab.put(vocabLines.get(i), i);
        }
        this.padId = padId;
        this.unkId = unkId;
        this.clsId = clsId;
        this.sepId = sepId;
        this.maxLength = maxLength;
    }

    /**
     * 编码为定长 id 序列（[CLS] + 正文 + [SEP] + [PAD] 填充）。
     *
     * @return 有效 token 数（含特殊符号），调用方据此生成 attention mask
     */
    public int encode(String text, int[] ids) {
        if (ids == null || ids.length != maxLength) {
            throw new IllegalArgumentException("ids 长度必须等于 maxLength");
        }
        List<String> pieces = new ArrayList<>();
        for (String word : basicTokenize(text)) {
            if (pieces.size() >= maxLength - 2) {
                break;
            }
            pieces.addAll(wordPiece(word));
        }
        int limit = Math.min(pieces.size(), maxLength - 2);
        ids[0] = clsId;
        for (int i = 0; i < limit; i++) {
            Integer id = vocab.get(pieces.get(i));
            ids[i + 1] = id == null ? unkId : id;
        }
        ids[limit + 1] = sepId;
        for (int i = limit + 2; i < ids.length; i++) {
            ids[i] = padId;
        }
        return limit + 2;
    }

    /** 基础切分：空白断词，CJK 与标点各自成词，其余合并为单词。 */
    private static List<String> basicTokenize(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        String normalized = normalize(text);
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < normalized.length(); ) {
            int cp = normalized.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (cp == 0 || cp == 0xFFFD || isControl(cp, type)) {
                continue;
            }
            if (isWhitespace(cp, type)) {
                flush(out, word);
            } else if (isCjk(cp)) {
                flush(out, word);
                out.add(new String(Character.toChars(cp)));
            } else if (isPunctuation(cp, type)) {
                flush(out, word);
                out.add(new String(Character.toChars(cp)));
            } else {
                word.appendCodePoint(cp);
            }
        }
        flush(out, word);
        return out;
    }

    /** 贪心最长匹配 WordPiece；任一片段无法命中时整词记为 [UNK]。 */
    private List<String> wordPiece(String word) {
        List<String> pieces = new ArrayList<>();
        if (word.isEmpty()) {
            return pieces;
        }
        int[] codePoints = word.codePoints().toArray();
        if (codePoints.length > MAX_CHARS_PER_WORD) {
            pieces.add(UNK_TOKEN);
            return pieces;
        }
        int start = 0;
        while (start < codePoints.length) {
            int end = codePoints.length;
            String matched = null;
            while (start < end) {
                String candidate = new String(codePoints, start, end - start);
                if (start > 0) {
                    candidate = "##" + candidate;
                }
                if (vocab.containsKey(candidate)) {
                    matched = candidate;
                    break;
                }
                end--;
            }
            if (matched == null) {
                pieces.clear();
                pieces.add(UNK_TOKEN);
                return pieces;
            }
            pieces.add(matched);
            start = end;
        }
        return pieces;
    }

    /** 小写化 + 去重音，与 BertTokenizer(lowercase=True, strip_accents=True) 一致。 */
    private static String normalize(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); ) {
            int cp = decomposed.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.getType(cp) != Character.NON_SPACING_MARK) {
                out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }

    private static void flush(List<String> out, StringBuilder word) {
        if (word.length() > 0) {
            out.add(word.toString());
            word.setLength(0);
        }
    }

    private static boolean isControl(int cp, int type) {
        if (cp == '\t' || cp == '\n' || cp == '\r') {
            return false;
        }
        return type == Character.CONTROL || type == Character.FORMAT;
    }

    private static boolean isWhitespace(int cp, int type) {
        return cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r'
                || type == Character.SPACE_SEPARATOR;
    }

    private static boolean isPunctuation(int cp, int type) {
        if (cp >= 33 && cp <= 47 || cp >= 58 && cp <= 64
                || cp >= 91 && cp <= 96 || cp >= 123 && cp <= 126) {
            return true;
        }
        return type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION;
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x20000 && cp <= 0x2A6DF)
                || (cp >= 0x2A700 && cp <= 0x2B73F)
                || (cp >= 0x2B740 && cp <= 0x2B81F)
                || (cp >= 0x2B820 && cp <= 0x2CEAF)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x2F800 && cp <= 0x2FA1F);
    }
}

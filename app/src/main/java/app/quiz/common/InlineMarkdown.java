package app.quiz.common;

import android.content.Context;
import android.text.SpannableStringBuilder;

import io.noties.markwon.Markwon;
import io.noties.markwon.SoftBreakAddsNewLinePlugin;

/**
 * 题目文本的 Markdown 渲染。
 * 统一交给 Markwon 解析（粗体、斜体、行内代码等）。
 * 通过 {@link SoftBreakAddsNewLinePlugin} 让题库 JSON 中的 \n 直接渲染为换行，
 * 不再需要行尾两个空格的 Markdown 硬换行写法。
 * 返回值仍为 Spanned，便于与题号等普通文本拼接。
 */
public final class InlineMarkdown {

    private static volatile Markwon markwon;

    private InlineMarkdown() {
    }

    /** 应用启动时初始化，避免每次渲染重复构建解析器。 */
    public static void init(Context context) {
        if (context == null || markwon != null)
            return;
        synchronized (InlineMarkdown.class) {
            if (markwon == null) {
                markwon = Markwon.builder(context.getApplicationContext())
                        .usePlugin(SoftBreakAddsNewLinePlugin.create())
                        .build();
            }
        }
    }

    /** 渲染为 Spanned；未初始化时退化为纯文本，保证调用方不受初始化顺序影响。 */
    public static CharSequence render(String text) {
        if (text == null || text.isEmpty())
            return new SpannableStringBuilder();
        Markwon instance = markwon;
        if (instance == null)
            return new SpannableStringBuilder(text);
        return instance.toMarkdown(text);
    }
}

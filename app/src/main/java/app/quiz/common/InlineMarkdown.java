package app.quiz.common;

import android.content.Context;
import android.text.SpannableStringBuilder;

import io.noties.markwon.Markwon;
import io.noties.markwon.SoftBreakAddsNewLinePlugin;

/**
 * 题目文本的 Markdown 渲染（Markwon）。通过 {@link SoftBreakAddsNewLinePlugin} 让 JSON 中的 \n 直接换行，
 * 无需行尾两空格硬换行；返回 Spanned，便于与题号拼接。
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

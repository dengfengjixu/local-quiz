package app.quiz.common;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import app.quiz.R;

/** 题目 ID 复制：封装剪贴板写入、触感反馈与提示文案，供答题页与背题页共用。 */
public final class QuestionIdCopy {
    /** 点击时动态提供当前题目 ID。 */
    public interface Provider {
        String getQuestionId();
    }

    private QuestionIdCopy() {
    }

    public static void bind(TextView chip, String questionId) {
        bind(chip, () -> questionId);
    }

    /** 绑定点击复制；回调返回 null 或空串时忽略。 */
    public static void bind(TextView chip, Provider provider) {
        if (chip == null) {
            return;
        }
        chip.setOnClickListener(v -> {
            String questionId = provider == null ? null : provider.getQuestionId();
            copy(v, questionId);
        });
    }

    public static void copy(View source, String questionId) {
        if (source == null || questionId == null || questionId.isEmpty()) {
            return;
        }
        Context ctx = source.getContext();
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        Haptics.tick(source);
        cm.setPrimaryClip(ClipData.newPlainText(
                ctx.getString(R.string.question_id_clip_label), questionId));
        Toast.makeText(ctx, ctx.getString(R.string.question_id_copied, questionId),
                Toast.LENGTH_SHORT).show();
    }
}

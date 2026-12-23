package app.quiz.memorize;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.recyclerview.widget.RecyclerView;

import app.quiz.R;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.common.InlineMarkdown;
import app.quiz.common.QuestionIdCopy;
import app.quiz.common.QuestionImageLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * 背题列表适配器（只读）：分类 chip + questionID + 题干 + 选项（正确项绿色高亮）+ 解析。
 * 选项行运行时动态 inflate，避免多层嵌套 RecyclerView。
 */
public final class MemorizeQuestionAdapter extends RecyclerView.Adapter<MemorizeQuestionAdapter.VH> {
    private final List<MemorizeViewModel.Item> data = new ArrayList<>();

    // 选项背景缓存：常规/正确各一份，避免滚动复用时每次 bind 重建 GradientDrawable
    private android.graphics.drawable.GradientDrawable bgNormal;
    private android.graphics.drawable.GradientDrawable bgCorrect;

    public void submitList(List<MemorizeViewModel.Item> items) {
        data.clear();
        if (items != null)
            data.addAll(items);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(parent);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        MemorizeViewModel.Item item = data.get(position);
        QuestionEntity q = item.question;

        // 宽屏（横屏 / 平板）：左题干、右选项与解析；竖屏上下堆叠
        boolean wide = h.itemView.getContext().getResources()
                .getConfiguration().screenWidthDp >= 600;
        applyTwoColumn(h, wide);

        boolean hasCategory = q.category != null && !q.category.isEmpty();
        h.categoryChip.setVisibility(hasCategory ? View.VISIBLE : View.GONE);
        if (hasCategory) {
            h.categoryChip.setText(q.category);
            startIcon(h.categoryChip, R.drawable.ic_tag,
                    ContextCompat.getColor(h.itemView.getContext(), R.color.semantic_on_surface_variant), 14);
        }

        h.idChip.setText(q.id);
        QuestionIdCopy.bind(h.idChip, q.id);
        // 题干前缀题号（列表内序号，从 1 开始）；concat 保留 InlineMarkdown 的 span 样式
        h.content.setText(android.text.TextUtils.concat((position + 1) + ". ",
                InlineMarkdown.render(q.content)));
        QuestionImageLoader.bind(h.questionImage, q.imagePath);

        h.optionContainer.removeAllViews();
        // 单选/判断题用 radio 图标，多选题保留 checkbox
        boolean radio = !"multiple".equals(q.type);
        for (int i = 0; i < item.options.size(); i++) {
            ViewGroup row = (ViewGroup) LayoutInflater.from(h.optionContainer.getContext())
                    .inflate(R.layout.item_memorize_option, h.optionContainer, false);
            ((TextView) row.findViewById(R.id.option_label))
                    .setText(String.valueOf((char) ('A' + i)));
            ((TextView) row.findViewById(R.id.option_text))
                    .setText(InlineMarkdown.render(item.options.get(i)));
            applyOptionStyle(row, item.correctIndexes.contains(i), radio);
            h.optionContainer.addView(row);
        }

        boolean hasExplain = q.explain != null && !q.explain.trim().isEmpty();
        h.explainBlock.setVisibility(hasExplain ? View.VISIBLE : View.GONE);
        if (hasExplain) {
            h.explainText.setText(InlineMarkdown.render(q.explain));
        }
    }

    /** 宽屏两栏：左题干、右选项/解析；竖屏恢复上下堆叠（每次 bind 幂等应用，兼容旋转）。 */
    private void applyTwoColumn(VH h, boolean wide) {
        h.columns.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams stemLp =
                (LinearLayout.LayoutParams) h.stemColumn.getLayoutParams();
        LinearLayout.LayoutParams detailLp =
                (LinearLayout.LayoutParams) h.detailColumn.getLayoutParams();
        float density = h.itemView.getResources().getDisplayMetrics().density;
        if (wide) {
            stemLp.width = 0;
            stemLp.weight = 1f;
            detailLp.width = 0;
            detailLp.weight = 1f;
            detailLp.topMargin = 0;
            detailLp.setMarginStart(Math.round(16 * density));
        } else {
            stemLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            stemLp.weight = 0f;
            detailLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            detailLp.weight = 0f;
            detailLp.topMargin = Math.round(14 * density);
            detailLp.setMarginStart(0);
        }
        h.stemColumn.setLayoutParams(stemLp);
        h.detailColumn.setLayoutParams(detailLp);
    }

    @Override
    public int getItemCount() {
        return data.size();
    }

    /** 正确项：薄荷绿底 + 绿色勾选/radio；常规项：白底描边。单选/判断用 radio，多选用 checkbox */
    private void applyOptionStyle(ViewGroup row, boolean correct, boolean radio) {
        row.setBackground(optionBackground(row, correct));

        ((ImageView) row.findViewById(R.id.option_checkbox)).setImageResource(correct
                ? (radio ? R.drawable.ic_radio_checked_green : R.drawable.ic_checkbox_checked_green)
                : (radio ? R.drawable.ic_radio_unchecked : R.drawable.ic_checkbox_unchecked));
        TextView text = row.findViewById(R.id.option_text);
        text.setTextColor(ContextCompat.getColor(row.getContext(), correct
                ? R.color.brand_on_success_container
                : R.color.semantic_on_surface));
        text.setTypeface(null, correct ? Typeface.BOLD : Typeface.NORMAL);
        // 字母标号：正确项跟随绿色前景，其余弱化为辅助色
        ((TextView) row.findViewById(R.id.option_label)).setTextColor(ContextCompat.getColor(
                row.getContext(), correct
                        ? R.color.brand_on_success_container
                        : R.color.semantic_on_surface_variant));
    }

    /** 选项背景（按状态缓存，同实例可安全共享给多个无状态行） */
    private android.graphics.drawable.GradientDrawable optionBackground(ViewGroup row,
            boolean correct) {
        android.graphics.drawable.GradientDrawable cached = correct ? bgCorrect : bgNormal;
        if (cached != null)
            return cached;
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(row, 14));
        d.setColor(ContextCompat.getColor(row.getContext(), correct
                ? R.color.brand_success_container
                : R.color.semantic_surface_variant));
        // 常规项仅浅灰底、无描边；仅正确揭示态保留绿色描边以强调
        if (correct) {
            d.setStroke((int) dp(row, 1), ContextCompat.getColor(row.getContext(), R.color.brand_success));
        }
        if (correct)
            bgCorrect = d;
        else
            bgNormal = d;
        return d;
    }

    /** TextView 左侧 compound 图标 */
    private static void startIcon(TextView tv, int iconRes, int tint, int sizeDp) {
        Drawable d = ContextCompat.getDrawable(tv.getContext(), iconRes);
        if (d == null)
            return;
        d = DrawableCompat.wrap(d.mutate());
        DrawableCompat.setTint(d, tint);
        int px = Math.round(sizeDp * tv.getResources().getDisplayMetrics().density);
        d.setBounds(0, 0, px, px);
        tv.setCompoundDrawablesRelative(d, null, null, null);
    }

    private static float dp(View v, int value) {
        return value * v.getResources().getDisplayMetrics().density;
    }

    static final class VH extends RecyclerView.ViewHolder {
        final LinearLayout columns;
        final LinearLayout stemColumn;
        final LinearLayout detailColumn;
        final TextView categoryChip;
        final TextView idChip;
        final TextView content;
        final ImageView questionImage;
        final ViewGroup optionContainer;
        final View explainBlock;
        final TextView explainText;

        VH(ViewGroup parent) {
            super(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_memorize_question, parent, false));
            columns = itemView.findViewById(R.id.item_columns);
            stemColumn = itemView.findViewById(R.id.stem_column);
            detailColumn = itemView.findViewById(R.id.detail_column);
            categoryChip = itemView.findViewById(R.id.question_category_chip);
            idChip = itemView.findViewById(R.id.question_id_chip);
            content = itemView.findViewById(R.id.question_content);
            questionImage = itemView.findViewById(R.id.question_image);
            optionContainer = itemView.findViewById(R.id.option_container);
            explainBlock = itemView.findViewById(R.id.explain_block);
            explainText = itemView.findViewById(R.id.explain_text);
        }
    }
}

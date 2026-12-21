package app.quiz.common;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/**
 * 轻量流式布局：子 View 一行放不下时自动折到下一行（用于答题页 chip 群）。
 * - 统一 itemSpacing 控制 chip 间距、lineSpacing 控制行距，子 View 不再各自设 margin
 * - GONE 的子 View 不占位（category 为空时自动让位）
 * - 宽度跟随父容器（match_parent），高度按内容自适应
 */
public class ChipFlowLayout extends ViewGroup {

    private static final int ITEM_SPACING_DP = 8;
    private static final int LINE_SPACING_DP = 8;

    public ChipFlowLayout(Context context) {
        super(context);
    }

    public ChipFlowLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ChipFlowLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int maxLineWidth = MeasureSpec.getSize(widthMeasureSpec)
                - getPaddingLeft() - getPaddingRight();
        int spacing = dp(ITEM_SPACING_DP);
        int lineSpacing = dp(LINE_SPACING_DP);

        int usedWidth = 0;
        int rowHeight = 0;
        int totalHeight = getPaddingTop() + getPaddingBottom();

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) {
                continue;
            }
            measureChild(child, widthMeasureSpec, heightMeasureSpec);
            int w = child.getMeasuredWidth();
            if (usedWidth > 0 && usedWidth + spacing + w > maxLineWidth) {
                // 折行：累计已完成的行高
                totalHeight += rowHeight + lineSpacing;
                usedWidth = 0;
                rowHeight = 0;
            }
            if (usedWidth > 0) {
                usedWidth += spacing;
            }
            usedWidth += w;
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
        }
        totalHeight += rowHeight;

        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), totalHeight);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int maxLineWidth = r - l - getPaddingLeft() - getPaddingRight();
        int spacing = dp(ITEM_SPACING_DP);
        int lineSpacing = dp(LINE_SPACING_DP);

        int usedWidth = 0;
        int rowHeight = 0;
        int x = getPaddingLeft();
        int y = getPaddingTop();

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) {
                continue;
            }
            int w = child.getMeasuredWidth();
            int h = child.getMeasuredHeight();
            if (usedWidth > 0 && usedWidth + spacing + w > maxLineWidth) {
                x = getPaddingLeft();
                y += rowHeight + lineSpacing;
                usedWidth = 0;
                rowHeight = 0;
            } else if (usedWidth > 0) {
                x += spacing;
            }
            child.layout(x, y, x + w, y + h);
            x += w;
            usedWidth += (usedWidth > 0 ? spacing : 0) + w;
            rowHeight = Math.max(rowHeight, h);
        }
    }

    /** dp → px */
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

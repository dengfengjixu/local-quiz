package app.quiz.common;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/**
 * 轻量流式布局：子 View 一行放不下自动折行（答题页 chip 群）。GONE 子 View 不占位；
 * 单个 chip 超过可用宽度时约束到整行并放开高度，让文本换行而非裁切。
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
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int horizontalPadding = getPaddingLeft() + getPaddingRight();
        // 未限定宽度时不做折行约束，按子 View 自然宽度测量
        int maxLineWidth = widthMode == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE
                : Math.max(0, widthSize - horizontalPadding);
        int spacing = dp(ITEM_SPACING_DP);
        int lineSpacing = dp(LINE_SPACING_DP);

        int usedWidth = 0;
        int rowHeight = 0;
        int maxRowWidth = 0;
        int totalHeight = getPaddingTop() + getPaddingBottom();

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) {
                continue;
            }
            measureChildInLine(child, widthMeasureSpec, heightMeasureSpec, maxLineWidth);
            int w = child.getMeasuredWidth();
            if (usedWidth > 0 && (long) usedWidth + spacing + w > maxLineWidth) {
                maxRowWidth = Math.max(maxRowWidth, usedWidth);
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
        maxRowWidth = Math.max(maxRowWidth, usedWidth);
        totalHeight += rowHeight;

        int desiredWidth = maxRowWidth + horizontalPadding;
        int measuredWidth = widthMode == MeasureSpec.UNSPECIFIED
                ? Math.max(desiredWidth, getSuggestedMinimumWidth())
                : resolveSize(Math.max(desiredWidth, getSuggestedMinimumWidth()), widthMeasureSpec);
        int measuredHeight = resolveSize(
                Math.max(totalHeight, getSuggestedMinimumHeight()), heightMeasureSpec);
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    /** 先按父约束测量；超宽时以整行宽度为上限、放开高度重测，让文本换行而不被裁切。 */
    private void measureChildInLine(View child, int widthMeasureSpec, int heightMeasureSpec,
            int maxLineWidth) {
        measureChild(child, widthMeasureSpec, heightMeasureSpec);
        if (child.getMeasuredWidth() > maxLineWidth) {
            int childWidthSpec = MeasureSpec.makeMeasureSpec(maxLineWidth, MeasureSpec.EXACTLY);
            int childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            child.measure(childWidthSpec, childHeightSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int maxLineWidth = Math.max(0, r - l - getPaddingLeft() - getPaddingRight());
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
            int w = Math.min(child.getMeasuredWidth(), maxLineWidth);
            int h = child.getMeasuredHeight();
            if (usedWidth > 0 && (long) usedWidth + spacing + w > maxLineWidth) {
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

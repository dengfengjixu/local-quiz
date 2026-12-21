package app.quiz.common;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * 轻量自绘快速滚动条（背题页长列表）。
 * <p>
 * 替代 RecyclerView 原生 fastScroll：原生句柄仅 4dp×24dp，触摸热区约等于句柄宽度，
 * 万题列表下几乎无法捏住拖动。本实现：
 * <ul>
 * <li>View 本身即 24dp 宽全高触摸条带，落指即拖，无需瞄准细柄；</li>
 * <li>拖动跟手：手指 y 按比例直接映射列表位置（scrollToPositionWithOffset 逐帧即时跟随）；</li>
 * <li>拖动时显示「x / 总数」气泡辅助定位；滚动或拖动后静止 1.2s 自动淡出，不打断阅读。</li>
 * </ul>
 */
public class FastScrollBar extends View {

    private static final float THUMB_WIDTH_DP = 6f;
    private static final float THUMB_WIDTH_DRAG_DP = 10f;
    private static final float THUMB_HEIGHT_DP = 48f;
    private static final float MARGIN_END_DP = 4f;
    private static final long HIDE_DELAY_MS = 1200L;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Runnable hideRunnable = () -> animate().alpha(0f).setDuration(220).start();

    private RecyclerView recycler;
    private RecyclerView.AdapterDataObserver dataObserver;
    private boolean dragging;
    /** 句柄中心 y（px）；-1 表示列表不可滚动、整体隐藏 */
    private float thumbCenterY = -1f;
    private int dragTarget = -1;

    private int colorPrimary;
    private int colorOnPrimary;

    public FastScrollBar(Context context) {
        super(context);
        init();
    }

    public FastScrollBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public FastScrollBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        TypedValue tv = new TypedValue();
        Context c = getContext();
        c.getTheme().resolveAttribute(com.google.android.material.R.attr.colorPrimary, tv, true);
        colorPrimary = tv.data;
        c.getTheme().resolveAttribute(com.google.android.material.R.attr.colorOnPrimary, tv, true);
        colorOnPrimary = tv.data;
        setAlpha(0f);
    }

    /** 绑定目标列表（重复调用安全） */
    public void attach(@NonNull RecyclerView target) {
        if (recycler != null) {
            recycler.removeOnScrollListener(scrollListener);
        }
        recycler = target;
        recycler.addOnScrollListener(scrollListener);
        RecyclerView.Adapter<?> adapter = target.getAdapter();
        if (adapter != null) {
            dataObserver = new RecyclerView.AdapterDataObserver() {
                @Override
                public void onChanged() {
                    post(() -> {
                        if (!dragging)
                            updateThumbFromScroll();
                    });
                }

                @Override
                public void onItemRangeInserted(int positionStart, int itemCount) {
                    onChanged();
                }
            };
            adapter.registerAdapterDataObserver(dataObserver);
        }
        post(() -> {
            updateThumbFromScroll();
            showTransiently();
        });
    }

    private final RecyclerView.OnScrollListener scrollListener = new RecyclerView.OnScrollListener() {
        @Override
        public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
            if (!dragging) {
                updateThumbFromScroll();
            }
            showTransiently();
        }
    };

    // ===== 位置同步 =====

    /** 按首个可见项在列表中的比例推算句柄位置 */
    private void updateThumbFromScroll() {
        if (recycler == null || getHeight() == 0)
            return;
        RecyclerView.Adapter<?> adapter = recycler.getAdapter();
        LinearLayoutManager lm = (LinearLayoutManager) recycler.getLayoutManager();
        if (adapter == null || lm == null)
            return;
        int count = adapter.getItemCount();
        int first = lm.findFirstVisibleItemPosition();
        int last = lm.findLastVisibleItemPosition();
        int visible = first < 0 ? 0 : last - first + 1;
        if (count == 0 || count <= visible) {
            // 一屏放得下：无需滚动条
            thumbCenterY = -1f;
            cancelHide();
            setAlpha(0f);
            return;
        }
        float ratio = Math.max(0, first) / (float) (count - visible);
        float thumbH = dp(THUMB_HEIGHT_DP);
        thumbCenterY = thumbH / 2f + ratio * (getHeight() - thumbH);
        invalidate();
    }

    // ===== 触摸拖动 =====

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (recycler == null)
            return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (thumbCenterY < 0)
                    return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                cancelHide();
                setAlpha(1f);
                moveTo(e.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging)
                    moveTo(e.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    dragTarget = -1;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    scheduleHide();
                    invalidate();
                }
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    /** 手指 y → 列表位置线性映射，即时滚动跟随 */
    private void moveTo(float y) {
        RecyclerView.Adapter<?> adapter = recycler.getAdapter();
        LinearLayoutManager lm = (LinearLayoutManager) recycler.getLayoutManager();
        if (adapter == null || lm == null)
            return;
        int count = adapter.getItemCount();
        if (count == 0)
            return;
        float thumbH = dp(THUMB_HEIGHT_DP);
        float usable = getHeight() - thumbH;
        float clamped = Math.max(thumbH / 2f, Math.min(y, thumbH / 2f + Math.max(0, usable)));
        float ratio = usable <= 0 ? 0f : (clamped - thumbH / 2f) / usable;
        int target = Math.round(ratio * (count - 1));
        if (target != dragTarget) {
            dragTarget = target;
            lm.scrollToPositionWithOffset(target, 0);
        }
        thumbCenterY = clamped;
        invalidate();
    }

    // ===== 绘制 =====

    @Override
    protected void onDraw(Canvas canvas) {
        if (thumbCenterY < 0 || getAlpha() <= 0f)
            return;
        float density = getResources().getDisplayMetrics().density;
        float thumbW = dp(dragging ? THUMB_WIDTH_DRAG_DP : THUMB_WIDTH_DP);
        float thumbH = dp(THUMB_HEIGHT_DP);
        float right = getWidth() - dp(MARGIN_END_DP);
        rect.set(right - thumbW, thumbCenterY - thumbH / 2f, right, thumbCenterY + thumbH / 2f);
        paint.setColor(colorPrimary);
        paint.setAlpha(dragging ? 255 : 140);
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, paint);

        if (dragging && dragTarget >= 0 && recycler != null && recycler.getAdapter() != null) {
            String text = (dragTarget + 1) + " / " + recycler.getAdapter().getItemCount();
            paint.setTextSize(18 * density);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            float textW = paint.measureText(text);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float padH = 20 * density;
            float padV = 12 * density;
            float bubbleW = textW + padH * 2;
            float bubbleH = (fm.descent - fm.ascent) + padV * 2;
            // 气泡固定在父布局（列表区）正中央：远离右缘手指不被遮挡；
            // 需父 FrameLayout clipChildren=false，允许画出本 View（24dp 宽）边界
            float parentW = getParent() instanceof View ? ((View) getParent()).getWidth() : getWidth();
            float centerX = getWidth() - parentW / 2f;
            float centerY = getHeight() / 2f;
            rect.set(centerX - bubbleW / 2f, centerY - bubbleH / 2f,
                    centerX + bubbleW / 2f, centerY + bubbleH / 2f);
            paint.setColor(colorPrimary);
            paint.setAlpha(235);
            canvas.drawRoundRect(rect, 14 * density, 14 * density, paint);
            paint.setColor(colorOnPrimary);
            paint.setAlpha(255);
            canvas.drawText(text, rect.left + padH, rect.top + padV - fm.ascent, paint);
            paint.setTypeface(null);
        }
    }

    // ===== 自动显隐 =====

    private void showTransiently() {
        if (thumbCenterY < 0)
            return;
        cancelHide();
        if (getAlpha() < 1f)
            animate().alpha(1f).setDuration(160).start();
        scheduleHide();
    }

    private void scheduleHide() {
        removeCallbacks(hideRunnable);
        postDelayed(hideRunnable, HIDE_DELAY_MS);
    }

    private void cancelHide() {
        removeCallbacks(hideRunnable);
        animate().cancel();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHide();
        if (recycler != null) {
            recycler.removeOnScrollListener(scrollListener);
            RecyclerView.Adapter<?> adapter = recycler.getAdapter();
            if (adapter != null && dataObserver != null) {
                adapter.unregisterAdapterDataObserver(dataObserver);
            }
        }
        super.onDetachedFromWindow();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}

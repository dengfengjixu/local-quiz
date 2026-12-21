package app.quiz.common;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;

import app.quiz.R;

import java.util.List;

/**
 * 锚定式模态菜单：替换 AppCompat PopupMenu，解决三个问题：
 * 1) 菜单容器使用 semantic_surface 卡片色，不跟随 M3 默认淡紫 surfaceContainer；
 * 2) 铺一层半透明遮罩（含系统栏区域），阻断背景点击，点遮罩 / 返回键关闭；
 * 3) 卡片宽度按内容撑开，右边缘与触发按钮对齐并贴在其下方（空间不足时翻转到上方）。
 */
public final class AnchoredMenu {

    /** 菜单项：danger 项图标与文字标红，dividerBefore 在它上方插入分组分隔线。 */
    public static final class Item {
        public final int id;
        public final int iconRes;
        public final String title;
        public final boolean danger;
        public final boolean dividerBefore;
        public final boolean sectionHeader;

        public Item(int id, int iconRes, String title) {
            this(id, iconRes, title, false, false, false);
        }

        public Item(int id, int iconRes, String title, boolean danger, boolean dividerBefore) {
            this(id, iconRes, title, danger, dividerBefore, false);
        }

        private Item(int id, int iconRes, String title, boolean danger,
                boolean dividerBefore, boolean sectionHeader) {
            this.id = id;
            this.iconRes = iconRes;
            this.title = title;
            this.danger = danger;
            this.dividerBefore = dividerBefore;
            this.sectionHeader = sectionHeader;
        }

        /** 非点击的分组标题，用于区分同一菜单内的不同操作域。 */
        public static Item section(String title, boolean dividerBefore) {
            return new Item(0, 0, title, false, dividerBefore, true);
        }
    }

    public interface OnItemSelected {
        void onItemSelected(int id);
    }

    private final FrameLayout host;
    private final View overlay;
    private final View scrim;
    private final View card;
    private final LinearLayout list;
    private final OnBackPressedCallback backCallback;
    private final boolean hostClipChildren;
    private boolean dismissed;
    private boolean flipAbove;

    public static AnchoredMenu show(Activity activity, View anchor, List<Item> items,
            OnItemSelected callback) {
        return new AnchoredMenu(activity, anchor, items, callback);
    }

    private AnchoredMenu(Activity activity, View anchor, List<Item> items,
            OnItemSelected callback) {
        host = activity.findViewById(android.R.id.content);
        LayoutInflater inflater = LayoutInflater.from(activity);
        overlay = inflater.inflate(R.layout.popup_menu_overlay, host, false);
        scrim = overlay.findViewById(R.id.menu_scrim);
        card = overlay.findViewById(R.id.menu_card);
        list = overlay.findViewById(R.id.menu_items);

        // 卡片尚未定位前必须不可见：快速连续点击时可能在 layoutCard 之前就被关闭，
        // 否则未定位的卡片会以默认位置（内容区左上角）绘制一帧，表现为左上角闪一下。
        card.setAlpha(0f);
        card.setVisibility(View.INVISIBLE);

        int dangerColor = ContextCompat.getColor(activity, R.color.brand_error);
        int dividerColor = ContextCompat.getColor(activity, R.color.semantic_outline_variant);
        float density = activity.getResources().getDisplayMetrics().density;

        for (Item item : items) {
            if (item.dividerBefore) {
                View divider = new View(activity);
                divider.setBackgroundColor(dividerColor);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        0, Math.max(1, Math.round(density)));
                dlp.topMargin = Math.round(4 * density);
                dlp.bottomMargin = Math.round(4 * density);
                list.addView(divider, dlp);
            }
            if (item.sectionHeader) {
                TextView header = (TextView) inflater.inflate(
                        R.layout.item_popup_menu_header, list, false);
                header.setText(item.title);
                list.addView(header);
                continue;
            }
            View row = inflater.inflate(R.layout.item_popup_menu_entry, list, false);
            ((ImageView) row.findViewById(R.id.menu_item_icon)).setImageResource(item.iconRes);
            TextView title = row.findViewById(R.id.menu_item_title);
            title.setText(item.title);
            if (item.danger) {
                title.setTextColor(dangerColor);
                ImageViewCompat.setImageTintList(row.findViewById(R.id.menu_item_icon),
                        ColorStateList.valueOf(dangerColor));
            }
            row.setOnClickListener(v -> {
                dismiss();
                callback.onItemSelected(item.id);
            });
            list.addView(row);
        }

        scrim.setOnClickListener(v -> dismiss());
        scrim.setAlpha(0f);
        hostClipChildren = host.getClipChildren();
        // 遮罩需要越出内容区盖住系统栏，因此放开宿主裁剪
        host.setClipChildren(false);
        host.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        backCallback = new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                dismiss();
            }
        };
        if (activity instanceof ComponentActivity) {
            ((ComponentActivity) activity).getOnBackPressedDispatcher().addCallback(backCallback);
        }

        overlay.post(() -> layoutCard(anchor));
    }

    /** 卡片宽度按内容撑开，右边缘对齐触发按钮并贴其下方；底部空间不足时翻转到上方。 */
    private void layoutCard(View anchor) {
        if (dismissed || host.getWidth() == 0)
            return;
        float density = card.getResources().getDisplayMetrics().density;
        int margin = Math.round(16 * density);
        int gap = Math.round(6 * density);
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        int maxWidth = Math.min(hostW - margin * 2, Math.round(280 * density));

        // 第一遍：按内容测量，得到贴合内容的宽度
        card.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST));
        int width = card.getMeasuredWidth();
        // 各行 / 分隔线统一撑满卡片宽度，保证点击水波纹横向一致
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            lp.width = width;
            child.setLayoutParams(lp);
        }
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST));
        int height = card.getMeasuredHeight();

        // 遮罩向系统栏外侧扩展，覆盖状态栏 / 导航栏区域
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(overlay);
        if (insets != null) {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) scrim.getLayoutParams();
            slp.leftMargin = -bars.left;
            slp.topMargin = -bars.top;
            slp.rightMargin = -bars.right;
            slp.bottomMargin = -bars.bottom;
            scrim.setLayoutParams(slp);
        }

        int[] anchorPos = new int[2];
        anchor.getLocationOnScreen(anchorPos);
        int[] hostPos = new int[2];
        host.getLocationOnScreen(hostPos);
        int anchorX = anchorPos[0] - hostPos[0];
        int anchorY = anchorPos[1] - hostPos[1];

        int x = anchorX + anchor.getWidth() - width;
        x = Math.max(margin, Math.min(x, hostW - margin - width));
        int y = anchorY + anchor.getHeight() + gap;
        flipAbove = false;
        if (y + height > hostH - margin) {
            y = Math.max(margin, anchorY - height - gap);
            flipAbove = true;
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, height);
        lp.leftMargin = x;
        lp.topMargin = y;
        card.setLayoutParams(lp);

        // 位置与尺寸确定后才允许绘制，避免任何一帧出现在错误位置
        card.setVisibility(View.VISIBLE);
        // 以靠近触发按钮的一角为缩放原点，展开时从按钮方向明显滑出并放大
        card.setPivotX(width);
        card.setPivotY(flipAbove ? height : 0f);
        float hiddenOffset = hiddenOffset(density);
        card.setAlpha(0f);
        card.setScaleX(0.82f);
        card.setScaleY(0.82f);
        card.setTranslationY(hiddenOffset);
        card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                .start();
        scrim.animate()
                .alpha(1f)
                .setDuration(240)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private float hiddenOffset(float density) {
        return (flipAbove ? 1f : -1f) * Math.round(12 * density);
    }

    private void removeOverlay() {
        ViewParent parent = overlay.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(overlay);
        }
    }

    public void dismiss() {
        if (dismissed)
            return;
        dismissed = true;
        backCallback.remove();
        host.setClipChildren(hostClipChildren);
        card.animate().cancel();
        scrim.animate().cancel();
        if (card.getVisibility() != View.VISIBLE) {
            removeOverlay();
            return;
        }
        float hiddenOffset = hiddenOffset(card.getResources().getDisplayMetrics().density);
        card.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .translationY(hiddenOffset)
                .setDuration(180)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(this::removeOverlay)
                .start();
        scrim.animate()
                .alpha(0f)
                .setDuration(180)
                .setInterpolator(new AccelerateInterpolator())
                .start();
    }
}

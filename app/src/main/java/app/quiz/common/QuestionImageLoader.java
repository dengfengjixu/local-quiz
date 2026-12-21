package app.quiz.common;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 题干图片加载与全屏查看：手写轻量实现，零三方依赖。
 *
 * - 绑定到列表 ImageView：后台线程按视图尺寸降采样解码，回主线程 setImageBitmap，
 *   用 view tag 记录当前路径，列表复用时丢弃过期解码结果，避免错图 / 闪烁。
 * - 缺图 / 路径空：隐藏占位，不留空白。
 * - 点击图片：弹出全屏 Dialog（FIT_CENTER），再次点击关闭。
 */
public final class QuestionImageLoader {

    /** 题干图片最大展示高度（dp），超出按比例缩放。 */
    private static final int MAX_HEIGHT_DP = 420;

    /** 单线程解码：避免列表快速滚动时并发解码峰值内存，串行也足够流畅。 */
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private QuestionImageLoader() {
    }

    /** 绑定题干图片；路径为空、文件缺失时隐藏。 */
    public static void bind(ImageView view, String path) {
        if (view == null)
            return;
        File file = validFile(path);
        if (file == null) {
            clear(view);
            return;
        }
        // 同一路径重复 bind（列表复用 / 重渲染）无需重新解码
        if (path.equals(view.getTag())) {
            view.setVisibility(View.VISIBLE);
            return;
        }
        view.setTag(path);
        view.setVisibility(View.VISIBLE);

        final String anchor = path;
        final int reqWidth = view.getWidth() > 0
                ? view.getWidth()
                : Math.max(1, view.getResources().getDisplayMetrics().widthPixels);
        final int maxHeight = Math.round(
                MAX_HEIGHT_DP * view.getResources().getDisplayMetrics().density);

        DECODER.execute(() -> {
            final Bitmap bmp = decodeSampled(file, reqWidth, maxHeight);
            MAIN.post(() -> {
                // 列表复用：tag 已被新路径覆盖，丢弃本次过期结果
                if (!anchor.equals(view.getTag()))
                    return;
                if (bmp != null) {
                    view.setImageBitmap(bmp);
                    view.setVisibility(View.VISIBLE);
                } else {
                    clear(view);
                }
            });
        });
        view.setOnClickListener(v -> showFullscreen(v.getContext(), path));
    }

    /** 打开全屏图片，再次点击图片关闭。 */
    public static void showFullscreen(Context context, String path) {
        File file = validFile(path);
        if (context == null || file == null)
            return;

        Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView fullImage = new ImageView(context);
        fullImage.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fullImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        fullImage.setContentDescription("题干图片，点击关闭");
        fullImage.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(fullImage);
        dialog.show();

        final int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        final int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        DECODER.execute(() -> {
            final Bitmap bmp = decodeSampled(file, screenWidth, screenHeight);
            MAIN.post(() -> {
                if (bmp != null)
                    fullImage.setImageBitmap(bmp);
            });
        });
    }

    private static void clear(ImageView view) {
        view.setTag(null);
        view.setImageDrawable(null);
        view.setOnClickListener(null);
        view.setVisibility(View.GONE);
    }

    /** 仅存在的本地文件才参与加载，避免缺图时留下空白占位。 */
    private static File validFile(String path) {
        if (path == null || path.isEmpty())
            return null;
        File file = new File(path);
        return file.isFile() ? file : null;
    }

    /**
     * 按目标尺寸计算 inSampleSize 降采样解码，控制内存峰值。
     * 解码失败 / 文件损坏返回 null。
     */
    private static Bitmap decodeSampled(File file, int reqWidth, int reqHeight) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int sample = 1;
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w > 0 && h > 0 && (h > reqHeight || w > reqWidth)) {
                int halfH = h / 2;
                int halfW = w / 2;
                while ((halfH / sample) >= reqHeight && (halfW / sample) >= reqWidth) {
                    sample *= 2;
                }
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }
}

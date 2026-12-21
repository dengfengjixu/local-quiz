package app.quiz.common;

import android.os.Build;
import android.os.Bundle;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.graphics.Insets;
import app.quiz.R;

/**
 * BaseActivity 是所有 Activity 的抽象基类，统一处理 edge-to-edge 系统栏避让，
 * 并对外提供预测性返回手势（Predictive Back）的进出场过渡动画注册入口。
 *
 * <p>
 * 系统栏避让：{@code WindowCompat#setDecorFitsSystemWindows(getWindow(), false)}
 * 关闭系统自动适配后，通过 {@code ViewCompat#setOnApplyWindowInsetsListener} 把
 * 状态栏/导航栏的 inset 吸收为根容器 padding，确保顶栏固定元素不被系统栏遮挡。
 *
 * <p>
 * 预测性返回：应用 {@code targetSdk 35}（Android 15）+ manifest 已开启
 * {@code enableOnBackInvokedCallback}，故 Android 14（API 34）起返回手势会实时预览
 * 上一页。二级页面（答题、背题）通过在 {@code onCreate} 调用
 * {@link #registerPredictiveBackTransitions()} 注册与页面切换方向对称的滑动动画，
 * 使手势预览与最终落页动画一致；主界面（根 Activity）不注册，保留系统默认的
 * 「回退到桌面」预测动画。API 34 以下由主题 {@code AppTheme.WindowAnimation} 提供
 * 等价的 280ms 滑动 + 渐隐动画，无需在代码中额外处理。
 */
public abstract class BaseActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        // 系统 bars 避让：根容器吸收状态栏/导航栏 inset，避免固定元素被遮挡
        ViewCompat.setOnApplyWindowInsetsListener(getWindow().getDecorView(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
    }

    /**
     * 注册预测性返回手势的进出场滑动过渡动画（仅 API 34+，即 Android 14+ 生效）。
     *
     * <p>
     * OPEN：进入动画，配合 HomeFragment 的 {@code startActivity}，使新页面从右侧
     * 滑入、旧页面左移淡出；CLOSE：退出动画，使上一页从左滑入、当前页右移淡出。
     * 二者方向严格对称（右进左出 → 左进右出），从而保证返回手势拖动时的预览画面
     * 与松手后的落页动画无缝衔接。
     *
     * <p>
     * 调用约束：须由需要「返回上一 Activity」的二级页面（QuizActivity /
     * MemorizeActivity）在自己的 {@code onCreate} 中调用；根 Activity（MainActivity）
     * 不应调用，以便返回手势回退桌面时走系统默认预测动画。
     */
    protected void registerPredictiveBackTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN,
                    R.anim.slide_in_right, R.anim.slide_out_left);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE,
                    R.anim.slide_in_left, R.anim.slide_out_right);
        }
    }
}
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
 * 所有 Activity 的基类：关闭系统自动适配，由根容器吸收系统栏 inset 作为 padding（edge-to-edge），
 * 并提供预测性返回过渡动画注册入口（targetSdk 35 + enableOnBackInvokedCallback）。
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
     * 注册预测性返回的进出场滑动过渡（仅 API 34+ 生效）：OPEN/CLOSE 方向对称，使手势预览与落页动画衔接。
     * 仅二级页面（QuizActivity / MemorizeActivity）调用；根 Activity（MainActivity）不调用，保留系统回退桌面动画。
     * API 34 以下由主题 AppTheme.WindowAnimation 提供等价动画。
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

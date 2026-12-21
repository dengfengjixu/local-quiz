package app.quiz.common;

import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * 触感反馈工具：统一封装系统振动/触感反馈。
 * minSdk 30 起 CLOCK_TICK / CONFIRM / REJECT 均可用，无需版本降级。
 */
public final class Haptics {

    private Haptics() {
    }

    public static void tick(View v) {
        if (v != null) {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    public static void confirm(View v) {
        if (v != null) {
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        }
    }

    public static void reject(View v) {
        if (v != null) {
            v.performHapticFeedback(HapticFeedbackConstants.REJECT);
        }
    }
}

package app.quiz.common;

import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;

/** 触感反馈封装；CONFIRM/REJECT 为 API 30 常量，低版本回落 CLOCK_TICK。 */
public final class Haptics {
    private Haptics() {
    }

    public static void tick(View v) {
        if (v != null) {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    public static void confirm(View v) {
        if (v == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        } else {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    public static void reject(View v) {
        if (v == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            v.performHapticFeedback(HapticFeedbackConstants.REJECT);
        } else {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }
}

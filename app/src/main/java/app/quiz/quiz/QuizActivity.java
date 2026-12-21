package app.quiz.quiz;

import android.os.Bundle;
import app.quiz.common.BaseActivity;
import app.quiz.R;
import dagger.hilt.android.AndroidEntryPoint;

@AndroidEntryPoint
public class QuizActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 预测性返回：注册进出场滑动过渡，使返回手势预览与落页动画一致
        registerPredictiveBackTransitions();
        setContentView(R.layout.activity_quiz);

        if (savedInstanceState == null) {
            String mode = getIntent().getStringExtra("mode");
            String bankId = getIntent().getStringExtra("bankId");
            // 缺失或无效模式统一回落为顺序练习
            if (!app.quiz.model.QuizMode.isValid(mode)) {
                mode = app.quiz.model.QuizMode.SEQUENTIAL;
            }
            QuizFragment fragment = new QuizFragment();
            Bundle args = new Bundle();
            args.putString("mode", mode);
            args.putString("bankId", bankId != null ? bankId : "");
            // null=整库（桌面快捷方式入口）；空串=默认章节；其他=指定章节
            if (getIntent().hasExtra("chapter")) {
                args.putString("chapter", getIntent().getStringExtra("chapter"));
            }
            fragment.setArguments(args);

            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.quiz_container, fragment)
                    .commit();
        }
    }
}

package app.quiz.memorize;

import android.os.Bundle;
import app.quiz.common.BaseActivity;
import app.quiz.R;
import dagger.hilt.android.AndroidEntryPoint;

@AndroidEntryPoint
public class MemorizeActivity extends BaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 预测性返回：注册与手势预览一致的进出场过渡
        registerPredictiveBackTransitions();
        setContentView(R.layout.activity_memorize);

        if (savedInstanceState == null) {
            String bankId = getIntent().getStringExtra("bankId");
            MemorizeFragment fragment = new MemorizeFragment();
            Bundle args = new Bundle();
            args.putString("bankId", bankId != null ? bankId : "");
            fragment.setArguments(args);

            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.memorize_container, fragment)
                    .commit();
        }
    }
}

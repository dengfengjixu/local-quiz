package app.quiz.home;

import android.os.Bundle;
import androidx.core.splashscreen.SplashScreen;
import app.quiz.common.BaseActivity;
import app.quiz.R;
import dagger.hilt.android.AndroidEntryPoint;

/**
 * 主界面 Activity：仅承载 HomeFragment，负责 edge-to-edge 系统栏。
 */
@AndroidEntryPoint
public class MainActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
    }
}

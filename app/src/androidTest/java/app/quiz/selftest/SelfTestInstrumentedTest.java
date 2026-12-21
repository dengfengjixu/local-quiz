package app.quiz.selftest;

import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * 破坏性端到端自测入口：只有显式创建 files/run_self_test 标记文件时才会执行，
 * 平时运行 connectedDebugAndroidTest 会自动跳过，不影响设备已有题库与进度。
 */
@RunWith(AndroidJUnit4.class)
public class SelfTestInstrumentedTest {

    @Test
    public void runSelfSmokeTestWhenMarkerPresent() throws Exception {
        Context ctx = ApplicationProvider.getApplicationContext();
        File marker = new File(ctx.getFilesDir(), SelfTestRunner.MARKER_FILE);
        Assume.assumeTrue("未写入 files/" + SelfTestRunner.MARKER_FILE + "，跳过破坏性端到端自测",
                marker.isFile());

        SelfTestRunner.runIfMarkerPresent(ctx);

        File report = new File(ctx.getFilesDir(), SelfTestRunner.REPORT_FILE);
        assertTrue("自测未生成报告文件", report.isFile());
        String json;
        try (FileInputStream in = new FileInputStream(report)) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        assertTrue("自测未通过：" + json,
                root.has("passed") && root.get("passed").getAsBoolean());
    }
}

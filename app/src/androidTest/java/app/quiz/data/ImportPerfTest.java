package app.quiz.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.gson.JsonParser;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.repository.BankRepository;
import app.quiz.data.repository.QuestionImageStore;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.repository.SemanticEmbeddingRepository;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.util.TextVectorizer;
import app.quiz.data.util.ZipQuestionPackage;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 题库导入性能 / 内存基线测试（设备或模拟器运行，仅测数据层，不触碰用户已有题库）。
 *
 * 运行方式：
 * adb shell am instrument -w \
 *   -e class app.quiz.data.ImportPerfTest \
 *   -e fixture perf_real.zip,perf_12k.zip \
 *   app.quiz.test/androidx.test.runner.AndroidJUnitRunner
 *
 * 题库 ZIP 需提前推送到 /sdcard/Android/data/app.quiz/files/perf/。
 * 结果同时打印到 logcat（前缀 IMPORT_PERF）并写入 perf/import_perf_report.txt。
 */
@RunWith(AndroidJUnit4.class)
public class ImportPerfTest {

    private static final String TAG = "ImportPerf";
    private static final String REPORT_FILE = "import_perf_report.txt";
    /** 测试题库名称前缀，用于识别并清理中断残留（fixture 生成脚本使用同前缀）。 */
    private static final String TEST_BANK_PREFIX = "性能测试-";

    @Test
    public void importSpeedAndMemory() throws Exception {
        Context ctx = ApplicationProvider.getApplicationContext();
        File dir = ctx.getExternalFilesDir("perf");
        List<File> fixtures = pickFixtures(dir);
        Assume.assumeTrue("未找到性能测试题库，请先推送到 " + dir, !fixtures.isEmpty());

        logDeviceProfile(ctx);
        boolean pin = !"0".equals(InstrumentationRegistry.getArguments().getString("pin", "1"));
        if (pin) {
            pinProcessToSlowestCore();
        } else {
            Log.i(TAG, "pin disabled, running on all cores");
        }
        // 启动时后台会补算缺失向量/聚类，等其结束后再测，避免污染计时与内存峰值
        settleBackgroundWork();
        cleanupLeftovers(ctx);

        for (File fixture : fixtures) {
            measureOne(ctx, fixture);
        }
    }

    /** 清理此前异常中断留下的测试题库（名称前缀固定，不会误删用户题库）。 */
    private void cleanupLeftovers(Context ctx) {
        AppDatabase db = AppDatabase.getInstance(ctx);
        QuestionImageStore imageStore = new QuestionImageStore(ctx);
        JsonImporter importer = new JsonImporter(db.questionDao(), imageStore);
        BankRepository bankRepo = new BankRepository(db.bankDao(), db.progressDao(),
                importer, db, imageStore);
        for (BankEntity bank : db.bankDao().getAll()) {
            if (bank.name != null && bank.name.startsWith(TEST_BANK_PREFIX)) {
                Log.i(TAG, "cleanup leftover test bank " + bank.name + " / " + bank.bankId);
                bankRepo.deleteBank(bank.bankId);
            }
        }
    }

    // ===== 单个题库的完整导入链路测量 =====

    private void measureOne(Context ctx, File file) throws Exception {
        long totalStart = SystemClock.elapsedRealtime();
        long vmHwmBefore = readVmHwmKb();
        long dbSizeBefore = dbSizeBytes(ctx);

        // 1) 整包读入内存（与 HomeViewModel.readZipFromUri 一致）
        long t = SystemClock.elapsedRealtime();
        byte[] bytes = readFile(file);
        long readMs = SystemClock.elapsedRealtime() - t;

        AppDatabase db = AppDatabase.getInstance(ctx);
        QuestionImageStore imageStore = new QuestionImageStore(ctx);
        JsonImporter importer = new JsonImporter(db.questionDao(), imageStore);
        BankRepository bankRepo = new BankRepository(db.bankDao(), db.progressDao(),
                importer, db, imageStore);
        QuestionRepository questionRepo = new QuestionRepository(db.questionDao(), db.bankDao(),
                importer, db, new SemanticEmbeddingRepository(db, ctx));

        // 2) ZIP 解包（图片全部驻留内存）
        t = SystemClock.elapsedRealtime();
        ZipQuestionPackage pkg = ZipQuestionPackage.parse(bytes);
        long unzipMs = SystemClock.elapsedRealtime() - t;
        long imageBytes = 0;
        for (byte[] image : pkg.images.values()) {
            imageBytes += image.length;
        }
        int imageCount = pkg.images.size();

        // 3) 题目 JSON 根节点整体解析（与 BackupRepository.decodeBankPackage 一致）
        t = SystemClock.elapsedRealtime();
        JsonParser.parseString(pkg.questionsJson);
        long jsonRootMs = SystemClock.elapsedRealtime() - t;
        // 根解析的临时对象在此丢弃，避免影响导入阶段的内存峰值统计
        bytes = null;

        MemSampler sampler = new MemSampler();
        sampler.start();

        long createdMs;
        long importMs;
        long clusterMs;
        long vectorizeMs;
        long cleanupMs;
        int imported = 0;
        BankEntity bank = null;
        boolean cleaned = false;
        try {
            // 4) 建库（按归一化内容指纹生成 bankId）
            t = SystemClock.elapsedRealtime();
            bank = bankRepo.createBankFromContent(pkg.manifest.name, "",
                    pkg.questionsJson, pkg.manifest.uuid);
            createdMs = SystemClock.elapsedRealtime() - t;

            // 5) 题目 + 图片 + 向量 + 聚类（生产导入主链路）
            t = SystemClock.elapsedRealtime();
            imported = questionRepo.importQuestions(bank.bankId, pkg.questionsJson, pkg);
            importMs = SystemClock.elapsedRealtime() - t;
            pkg = null;

            sampler.stopSampling();
            sampler.join(2000);
            long peakPssKb = sampler.peakPssKb;
            long peakJavaKb = sampler.peakJavaBytes / 1024;
            long peakNativeKb = sampler.peakNativeBytes / 1024;

            // 6) 附测：已有向量时的聚类重算耗时
            t = SystemClock.elapsedRealtime();
            new SemanticEmbeddingRepository(db, ctx).refreshNow(bank.bankId);
            clusterMs = SystemClock.elapsedRealtime() - t;

            // 7) 附测：全量文本哈希向量化（128 维兜底路径）耗时
            t = SystemClock.elapsedRealtime();
            List<QuestionEntity> questions = db.questionDao().getByBankId(bank.bankId);
            for (QuestionEntity question : questions) {
                byte[] vector = TextVectorizer.encode(TextVectorizer.vectorize(
                        question.content, question.options, question.category));
                if (vector.length == 0) {
                    throw new IllegalStateException("向量为空");
                }
            }
            vectorizeMs = SystemClock.elapsedRealtime() - t;

            long dbSizeAfter = dbSizeBytes(ctx);
            long vmHwmAfter = readVmHwmKb();

            // 8) 清理：删除本次测试创建的题库（不影响用户已有题库）
            t = SystemClock.elapsedRealtime();
            bankRepo.deleteBank(bank.bankId);
            cleaned = true;
            cleanupMs = SystemClock.elapsedRealtime() - t;

            assertEquals(0, db.questionDao().countByBankId(bank.bankId));
            assertNull(bankRepo.getBankById(bank.bankId));

            StringBuilder sb = new StringBuilder();
            sb.append("IMPORT_PERF {");
            sb.append("\"fixture\":").append(quote(file.getName()));
            sb.append(",\"fileMB\":").append(mb(file.length()));
            sb.append(",\"questions\":").append(imported);
            sb.append(",\"images\":").append(imageCount);
            sb.append(",\"imageMB\":").append(mb(imageBytes));
            sb.append(",\"readMs\":").append(readMs);
            sb.append(",\"unzipMs\":").append(unzipMs);
            sb.append(",\"jsonRootMs\":").append(jsonRootMs);
            sb.append(",\"createBankMs\":").append(createdMs);
            sb.append(",\"importMs\":").append(importMs);
            sb.append(",\"clusterRecalcMs\":").append(clusterMs);
            sb.append(",\"vectorizeMs\":").append(vectorizeMs);
            sb.append(",\"cleanupMs\":").append(cleanupMs);
            sb.append(",\"totalMs\":").append(SystemClock.elapsedRealtime() - totalStart);
            sb.append(",\"peakPssMB\":").append(mb(peakPssKb * 1024));
            sb.append(",\"peakJavaHeapMB\":").append(mb(peakJavaKb * 1024));
            sb.append(",\"peakNativeHeapMB\":").append(mb(peakNativeKb * 1024));
            sb.append(",\"vmHwmBeforeMB\":").append(mb(vmHwmBefore * 1024));
            sb.append(",\"vmHwmAfterMB\":").append(mb(vmHwmAfter * 1024));
            sb.append(",\"dbGrowthMB\":").append(mb(dbSizeAfter - dbSizeBefore));
            sb.append(",\"dbTotalMB\":").append(mb(dbSizeAfter));
            sb.append("}");
            Log.i(TAG, sb.toString());
            appendReport(ctx, sb.toString());
        } finally {
            sampler.stopSampling();
            sampler.join(500);
            if (!cleaned && bank != null) {
                try {
                    bankRepo.deleteBank(bank.bankId);
                } catch (RuntimeException e) {
                    Log.w(TAG, "清理测试题库失败，bankId=" + bank.bankId, e);
                }
            }
        }
    }

    // ===== 设备信息 / 低端环境模拟 =====

    private void logDeviceProfile(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        StringBuilder sb = new StringBuilder();
        int cores = Runtime.getRuntime().availableProcessors();
        sb.append("cores=").append(cores);
        sb.append(" cpuMaxFreq=").append(readCpuFreqs().toString());
        if (am != null) {
            sb.append(" heapLimitMB=").append(am.getMemoryClass());
            sb.append(" largeHeapLimitMB=").append(am.getLargeMemoryClass());
        }
        sb.append(" runtimeMaxHeapMB=").append(Runtime.getRuntime().maxMemory() / (1024 * 1024));
        sb.append(" cpusAllowed=").append(readAllowedCpus());
        String line = "IMPORT_PERF_DEVICE {" + sb + "}";
        Log.i(TAG, line);
        appendReport(ctx, line);
    }

    /**
     * 模拟低端机 CPU：把进程全部线程绑定到主频最低的核心（小核），
     * 让计算与 GC 只能在单个小核上完成。
     */
    private void pinProcessToSlowestCore() {
        List<Long> freqs = readCpuFreqs();
        int target = 0;
        long min = Long.MAX_VALUE;
        for (int i = 0; i < freqs.size(); i++) {
            long freq = freqs.get(i);
            if (freq > 0 && freq < min) {
                min = freq;
                target = i;
            }
        }
        String mask = Long.toHexString(1L << target);
        List<String> tids = listTids();
        int ok = 0;
        for (String tid : tids) {
            if (runTaskset(mask, tid)) {
                ok++;
            }
        }
        Log.i(TAG, "pin threads=" + tids.size() + " ok=" + ok + " cpu=" + target
                + " mask=" + mask + " allowed=" + readAllowedCpus());
        appendReport(null, "IMPORT_PERF_PIN cpu=" + target + " threads=" + tids.size()
                + " ok=" + ok + " allowed=" + readAllowedCpus());
    }

    private static boolean runTaskset(String mask, String tid) {
        Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/taskset", "-p", mask, tid)
                    .redirectErrorStream(true).start();
            drain(process.getInputStream());
            return process.waitFor() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    private static List<String> listTids() {
        List<String> tids = new ArrayList<>();
        File[] files = new File("/proc/self/task").listFiles();
        if (files == null) {
            tids.add(String.valueOf(android.os.Process.myPid()));
            return tids;
        }
        for (File f : files) {
            tids.add(f.getName());
        }
        Collections.sort(tids);
        return tids;
    }

    private static List<Long> readCpuFreqs() {
        List<Long> freqs = new ArrayList<>();
        for (int i = 0; i < Runtime.getRuntime().availableProcessors(); i++) {
            freqs.add(readLongFile("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq"));
        }
        return freqs;
    }

    private static String readAllowedCpus() {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Cpus_allowed_list:")) {
                    return line.substring("Cpus_allowed_list:".length()).trim();
                }
            }
        } catch (IOException ignored) {
        }
        return "?";
    }

    private static long readVmHwmKb() {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("VmHWM:")) {
                    return Long.parseLong(line.replaceAll("[^0-9]", ""));
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** 等待启动补算（后台向量/聚类）结束，避免污染计时。 */
    private void settleBackgroundWork() {
        for (int i = 0; i < 20; i++) {
            boolean busy = false;
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                if ("semantic-embedding".equals(thread.getName()) && thread.isAlive()
                        && thread.getState() == Thread.State.RUNNABLE) {
                    busy = true;
                    break;
                }
            }
            if (!busy) {
                break;
            }
            SystemClock.sleep(500);
        }
        SystemClock.sleep(1500);
        Log.i(TAG, "background settled, javaHeapMB="
                + (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                / (1024 * 1024));
    }

    // ===== 采样器 =====

    /** 50ms 采样进程 PSS / Java 堆 / Native 堆，记录导入过程峰值。 */
    private static final class MemSampler extends Thread {
        volatile boolean running = true;
        long peakPssKb;
        long peakJavaBytes;
        long peakNativeBytes;
        private final Debug.MemoryInfo info = new Debug.MemoryInfo();

        MemSampler() {
            super("import-perf-mem");
            setDaemon(true);
        }

        void stopSampling() {
            running = false;
        }

        @Override
        public void run() {
            Runtime rt = Runtime.getRuntime();
            while (running) {
                Debug.getMemoryInfo(info);
                peakPssKb = Math.max(peakPssKb, info.getTotalPss());
                peakJavaBytes = Math.max(peakJavaBytes, rt.totalMemory() - rt.freeMemory());
                peakNativeBytes = Math.max(peakNativeBytes, Debug.getNativeHeapAllocatedSize());
                // 100ms 采样：读取 smaps 本身有开销，避免过度干扰被测进程
                SystemClock.sleep(100);
            }
        }
    }

    // ===== 工具 =====

    private static List<File> pickFixtures(File dir) {
        List<File> out = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) {
            return out;
        }
        String arg = InstrumentationRegistry.getArguments().getString("fixture", "");
        if (arg != null && !arg.trim().isEmpty()) {
            for (String name : arg.split(",")) {
                File f = new File(dir, name.trim());
                if (f.isFile()) {
                    out.add(f);
                }
            }
            return out;
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".zip")) {
                    out.add(f);
                }
            }
            Collections.sort(out, (a, b) -> a.getName().compareTo(b.getName()));
        }
        return out;
    }

    private static byte[] readFile(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void drain(InputStream in) {
        byte[] buffer = new byte[1024];
        try {
            while (in.read(buffer) != -1) {
                // discard
            }
        } catch (IOException ignored) {
        }
    }

    private static long readLongFile(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(32);
            byte[] buffer = new byte[32];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            return Long.parseLong(out.toString(StandardCharsets.UTF_8.name()).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static long dbSizeBytes(Context ctx) {
        File db = ctx.getDatabasePath("quiz_practice.db");
        long total = db.length();
        File wal = new File(db.getPath() + "-wal");
        if (wal.exists()) {
            total += wal.length();
        }
        return total;
    }

    private static void appendReport(Context ctx, String line) {
        if (ctx == null) {
            return;
        }
        File dir = ctx.getExternalFilesDir("perf");
        if (dir == null) {
            return;
        }
        try (FileOutputStream fos = new FileOutputStream(new File(dir, REPORT_FILE), true)) {
            fos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f", bytes / 1048576.0);
    }

    private static String quote(String s) {
        return "\"" + (s == null ? "" : s.replace("\"", "\\\"")) + "\"";
    }
}

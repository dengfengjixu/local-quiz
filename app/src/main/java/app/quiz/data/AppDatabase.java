package app.quiz.data;

import android.annotation.SuppressLint;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room3.Database;
import androidx.room3.Room;
import androidx.room3.RoomDatabase;
import androidx.room3.util.DBUtil;
import androidx.sqlite.SQLite;
import androidx.sqlite.SQLiteConnection;
import androidx.sqlite.SQLiteStatement;
import androidx.sqlite.driver.bundled.BundledSQLiteDriver;

import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionEmbeddingDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.dao.QuizSessionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.ProgressEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.entity.QuestionEmbeddingEntity;
import app.quiz.data.entity.QuestionProgressEntity;
import app.quiz.data.entity.QuizSessionEntity;
import app.quiz.data.entity.QuizSessionResultEntity;

import kotlin.Unit;
import kotlin.coroutines.Continuation;

/**
 * Room 数据库。
 *
 * questions_fts 通过 raw SQL 创建（Room @Fts4 不支持 FTS5）：
 * - 普通 FTS5 表仅索引 questions.search_text，rowid 与 questions.rowid 一一对应
 * - INSERT/UPDATE/DELETE 触发器自动同步索引
 * - search_text 与 MATCH 查询统一由 SearchTokenizer 切分，支持 CJK 单字与词中检索
 * - 使用应用内置 SQLite，保证不同系统镜像上的 FTS5 行为一致
 *
 * 版本 1：当前 schema 基线（题库 uuid NOT NULL、全链路外键级联、题库级进度计数缓存、
 * 唯一 content_hash）。
 * 修改表结构时必须递增版本号并补充对应 schema 快照。
 */
@Database(entities = { QuestionEntity.class, BankEntity.class,
        ProgressEntity.class,
        QuestionProgressEntity.class, QuestionEmbeddingEntity.class,
        QuizSessionEntity.class, QuizSessionResultEntity.class },
        version = 1, exportSchema = true)
public abstract class AppDatabase extends RoomDatabase {

    private static volatile AppDatabase INSTANCE;

    public abstract QuestionDao questionDao();

    public abstract QuestionEmbeddingDao questionEmbeddingDao();

    public abstract BankDao bankDao();

    public abstract ProgressDao progressDao();

    public abstract QuestionProgressDao questionProgressDao();

    public abstract QuizSessionDao quizSessionDao();

    public static AppDatabase getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (AppDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = Room.databaseBuilder(
                            context.getApplicationContext(),
                            AppDatabase.class,
                            "quiz_practice.db")
                            .setDriver(new BundledSQLiteDriver())
                            .addCallback(new Callback() {
                                @Override
                                public Object onCreate(@NonNull SQLiteConnection db,
                                        @NonNull Continuation<? super Unit> continuation) {
                                    rebuildFts5Table(db);
                                    return Unit.INSTANCE;
                                }

                                @Override
                                public Object onDestructiveMigration(@NonNull SQLiteConnection db,
                                        @NonNull Continuation<? super Unit> continuation) {
                                    // Room 不负责手工虚拟表与触发器，破坏性升级后必须显式重建。
                                    rebuildFts5Table(db);
                                    return Unit.INSTANCE;
                                }

                                @Override
                                public Object onOpen(@NonNull SQLiteConnection db,
                                        @NonNull Continuation<? super Unit> continuation) {
                                    ensureFts5Table(db);
                                    return Unit.INSTANCE;
                                }
                            })
                            .build();
                }
            }
        }
        return INSTANCE;
    }

    /** 保留原 Repository 的同步事务调用形式，由 Room 3 官方阻塞桥接执行。 */
    @SuppressLint("RestrictedApi")
    public static void runInTransaction(RoomDatabase database, Runnable block) {
        DBUtil.performInTransactionBlocking(database, () -> {
            block.run();
            return Unit.INSTANCE;
        });
    }

    /** 删除旧结构后重建普通 FTS5 表、rowid 触发器及当前题目的完整索引。 */
    static void rebuildFts5Table(@NonNull SQLiteConnection db) {
        dropFts5Objects(db);
        createFts5Table(db);
    }

    private static void dropFts5Objects(@NonNull SQLiteConnection db) {
        SQLite.execSQL(db, "DROP TRIGGER IF EXISTS questions_ai");
        SQLite.execSQL(db, "DROP TRIGGER IF EXISTS questions_ad");
        SQLite.execSQL(db, "DROP TRIGGER IF EXISTS questions_au");
        SQLite.execSQL(db, "DROP TABLE IF EXISTS questions_fts");
    }

    private static void createFts5Table(@NonNull SQLiteConnection db) {
        SQLite.execSQL(db,
                "CREATE VIRTUAL TABLE questions_fts USING fts5(" +
                        "  search_text, " +
                        "  tokenize='unicode61 remove_diacritics 2'" +
                        ");");

        SQLite.execSQL(db,
                "CREATE TRIGGER questions_ai AFTER INSERT ON questions BEGIN " +
                        "  INSERT INTO questions_fts(rowid, search_text) " +
                        "  VALUES (new.rowid, new.search_text);" +
                        "END;");

        SQLite.execSQL(db,
                "CREATE TRIGGER questions_ad AFTER DELETE ON questions BEGIN " +
                        "  DELETE FROM questions_fts WHERE rowid = old.rowid;" +
                        "END;");

        SQLite.execSQL(db,
                "CREATE TRIGGER questions_au AFTER UPDATE ON questions BEGIN " +
                        "  DELETE FROM questions_fts WHERE rowid = old.rowid;" +
                        "  INSERT INTO questions_fts(rowid, search_text) " +
                        "  VALUES (new.rowid, new.search_text);" +
                        "END;");

        SQLite.execSQL(db,
                "INSERT INTO questions_fts(rowid, search_text) " +
                        "SELECT rowid, search_text FROM questions;");
    }

    /** 手工 FTS 对象不完整或索引行数与题目表不一致时按当前 questions 数据重建。 */
    private static void ensureFts5Table(@NonNull SQLiteConnection db) {
        try (SQLiteStatement statement = db.prepare(
                "SELECT COUNT(*) FROM sqlite_master WHERE " +
                        "(type='table' AND name='questions_fts') OR " +
                        "(type='trigger' AND name IN ('questions_ai','questions_ad','questions_au'))")) {
            if (statement.step() && statement.getLong(0) == 4
                    && ftsRowCountMatchesQuestions(db)) {
                return;
            }
        }
        rebuildFts5Table(db);
    }

    /** FTS 索引行数与题目表一致才视为完整，缺行或残留均触发全量重建。 */
    private static boolean ftsRowCountMatchesQuestions(@NonNull SQLiteConnection db) {
        try (SQLiteStatement questions = db.prepare("SELECT COUNT(*) FROM questions");
                SQLiteStatement fts = db.prepare("SELECT COUNT(*) FROM questions_fts")) {
            return questions.step() && fts.step()
                    && questions.getLong(0) == fts.getLong(0);
        }
    }
}

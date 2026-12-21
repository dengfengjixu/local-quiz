package app.quiz.di;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import javax.inject.Singleton;

import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.components.SingletonComponent;

/** 应用级杂项依赖：磁盘 IO 线程等 */
@Module
@InstallIn(SingletonComponent.class)
public final class AppModule {

    private AppModule() {
    }

    /** 单线程串行磁盘执行器：保证进度写库顺序，避免并发写冲突 */
    @Singleton
    @Provides
    @DiskIO
    public static Executor provideDiskIOExecutor() {
        return Executors.newSingleThreadExecutor();
    }
}

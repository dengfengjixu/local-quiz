package app.quiz.di;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import javax.inject.Qualifier;

/** 磁盘 IO 单线程执行器限定符。 */
@Qualifier
@Retention(RetentionPolicy.RUNTIME)
public @interface DiskIO {
}

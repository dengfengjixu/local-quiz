package app.quiz.di;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import javax.inject.Qualifier;

/** 磁盘 IO 线程池限定符（单线程串行化，保证写库顺序） */
@Qualifier
@Retention(RetentionPolicy.RUNTIME)
public @interface DiskIO {
}

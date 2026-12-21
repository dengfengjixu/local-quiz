# =====================================================================
# proguard-rules.pro  (R8 full mode / AGP 9.5.3 / JDK 17)
# build.gradle: getDefaultProguardFile('proguard-android-optimize.txt')
# 核心原则: 只 keep 真正被反射访问的东西; 业务代码交给 R8 正常裁剪+混淆。
# =====================================================================

# 1. 属性保留(反射/泛型/注解/崩溃栈) —— 合并为一条, 不再分散重复
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes *Annotation*, AnnotationDefault, RuntimeVisibleAnnotations, RuntimeInvisibleAnnotations
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 2. @Keep 注解驱动(主力手段: 反射类打 @Keep 即可, 比按包名 keep 更精准)
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * { @androidx.annotation.Keep *; }

# 3. Gson: 仅操作 JsonElement 树与基础容器，无需反射访问业务 POJO
#    TypeToken 匿名子类泛型签名保留( object : TypeToken<List<X>>(){} 必留 )
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers class * extends com.google.gson.TypeAdapter {
    *** create(..);
}
-dontwarn com.google.gson.**

# 4. Room 3: 实体/DAO 反射访问(库自带 consumer rules, 不要 keep androidx.room3.** 整库)
-keep @androidx.room3.Entity class * { *; }
-keep @androidx.room3.Dao interface * { *; }
-keep class * extends androidx.room3.RoomDatabase { <init>(); }
-keep class * implements androidx.room3.migration.Migration { *; }
-dontwarn androidx.room3.paging.**

# 5. Hilt / Dagger: 生成组件由框架反射装配(兜底规则)
-dontwarn dagger.hilt.**
-keep class dagger.hilt.** { *; }
-keep class * extends dagger.hilt.android.internal.lifecycle.HiltViewModelFactory { *; }
-keep class * implements dagger.hilt.android.internal.managers.** { *; }
-keep class **_*HiltModules* { *; }
-keep class **_*_MembersInjector { *; }
-keep class **Hilt_** { *; }

# 6. Android 框架反射入口(显式列出更稳)
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends androidx.fragment.app.Fragment
-keep public class * extends androidx.lifecycle.ViewModel
# ViewBinding 生成类
-keep class * implements androidx.viewbinding.ViewBinding {
    public static *** inflate(android.view.LayoutInflater);
    public static *** bind(android.view.View);
}
# 自定义 View 的 XML 构造
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet);
}
# 枚举反射
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 7. 优化开关(full mode 下真正生效; 前提是已删掉整包 keep)
#    若确认 release 还要留错误日志, 删掉下面 v/d/i 即可, 别误删 e 以外
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
}
-allowaccessmodification
-repackageclasses ''

# 8. 第三方噪音抑制
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
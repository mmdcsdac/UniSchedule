# ============================================================
# UniSchedule R8 规则
# ============================================================

# ---------- Apache POI ----------
# POI / xmlbeans 大量使用反射读取 XML schema 与类型映射，
# 不保留会被 R8 剥掉，典型症状是打开 .xlsx 时抛 XmlException。
# 注意 keep 语法：`*` 只匹配方法与字段、不匹配构造器。
# POI 的日志工厂靠 Class.newInstance() 反射创建 NullLogger，
# 构造器被剥掉 → ExceptionInInitializerError，真机踩过，必须显式保留 <init>。
-keep class org.apache.poi.** { <init>(...); *; }
-keep class org.apache.xmlbeans.** { <init>(...); *; }
-keep class org.openxmlformats.** { <init>(...); *; }
-keep class com.microsoft.schemas.** { <init>(...); *; }
-dontwarn org.apache.poi.**
-dontwarn org.apache.xmlbeans.**
-dontwarn org.openxmlformats.**
-dontwarn com.microsoft.schemas.**
-dontwarn org.w3c.dom.**
-dontwarn javax.xml.**
-dontwarn java.awt.**
-dontwarn org.apache.commons.**
-dontwarn org.slf4j.**

# ---------- log4j-api（POI 5 的日志依赖） ----------
# POI 5 的 IOUtils 等类在静态初始化里直接调 LogManager，
# 而 log4j 自己也有 Class.newInstance() 反射（DefaultFlowMessageFactory）。
# 构造器被剥 → ExceptionInInitializerError，与 POI 同款坑。
-keep class org.apache.logging.log4j.** { <init>(...); *; }
-dontwarn org.apache.logging.log4j.**

# ---------- POI 的传递依赖：commons-compress / math3 / collections4 ----------
# commons-compress 的 ZipExtraField 实现类按 Class.forName().newInstance()
# 反射创建（打开 xlsx 必经路径），math3 与 collections4 同样有反射惯用法。
# 与 POI 同款坑，构造器一并保留。
-keep class org.apache.commons.compress.** { <init>(...); *; }
-keep class org.apache.commons.math3.** { <init>(...); *; }
-keep class org.apache.commons.collections4.** { <init>(...); *; }
# stax 在 Android 上是平台内置的，忽略警告即可
-dontwarn javax.xml.stream.**

# ---------- OpenCSV ----------
-keep class com.opencsv.** { *; }
-dontwarn com.opencsv.**
# opencsv 5.x 的可选依赖（未引入）
-dontwarn org.apache.commons.lang3.**
-dontwarn org.apache.commons.beanutils.**
-dontwarn org.apache.commons.collections4.**
-dontwarn com.github.miachm.sods.**

# ---------- Room ----------
# Room 生成的实现类由反射按名字查找
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-dontwarn androidx.room.paging.**

# ---------- kotlinx.coroutines ----------
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.**

# ---------- 数据层 ----------
# Phase 1 的 Room 实体 / Phase 5 的日历映射模型会被反射访问，保留成员名
-keep class com.unischedule.data.entity.** { *; }

# ---------- 调试信息 ----------
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

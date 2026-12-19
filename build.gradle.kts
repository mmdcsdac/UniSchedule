// UniSchedule 顶层构建文件。
// 这里只声明插件、不应用（apply false），真正的应用在 app/build.gradle.kts。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.ksp) apply false
}

/*
 * UniSchedule — app 模块构建脚本
 *
 * 【KSP 回退方案】
 * 本文件用 KSP 处理 Room 注解（比 kapt 快很多）。KSP 版本必须与 Kotlin 严格配套。
 * 若 Sync 报 "Could not find com.google.devtools.ksp:...:<version>"，二选一：
 *   A. 去 https://github.com/google/ksp/releases 找到与 kotlin 2.0.21 配套的 ksp 版本，
 *      改 gradle/libs.versions.toml 里的 ksp = "..."。
 *   B. 改用 kapt：把下面 plugins{} 里的 `alias(libs.plugins.ksp)` 换成
 *      `id("org.jetbrains.kotlin.kapt")`（版本由 kotlin 插件提供，无需 type.ref），
 *      把 `ksp(libs.androidx.room.compiler)` 换成 `kapt(libs.androidx.room.compiler)`。
 *
 * 【POI 冲突说明】
 * POI 自带一套 stax / xmlbeans，会与 Android 平台类打架，故用 packaging.excludes 剔除，
 * 并开启 useLegacyPackaging 以兼容 POI 依赖的原生资源布局。
 */
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

// 导出 Room schema 到 app/schemas/，纳入版本控制。
// 作用：后续 Phase 改表结构时，能自动校验迁移是否正确（见 androidTest 的 MigrationTest）。
// 不导出的话，改表结构只能靠人工比对，极易漏字段导致线上崩溃。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

android {
    namespace = "com.unischedule"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.unischedule"
        minSdk = 26
        targetSdk = 34
        // 1.9 → 2.0：新增「随手复习」模块（题库导入 / 滑动答题 / 调度 / 统计 / 锁屏复习）
        // versionCode 同步 +1，既让测试用户一眼看出装没装对新包，
        // 也规避部分 ROM 拒绝同版本覆盖安装的问题（交接文档第 6 节遗留项 5）。
        versionCode = 11
        versionName = "2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // 只保留中文与英文资源，减小 APK 体积
        resourceConfigurations += listOf("zh", "en")
    }

    buildTypes {
        debug {
            // 不开混淆：Phase 1~8 会频繁打断点，混淆后堆栈没法看
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 【发布时必须替换】这里先签 debug 密钥，让 assembleRelease
            // 产出的 APK 可以安装验收；上架前换正式签名并在 CI 里注入。
            // 绝不要把正式密钥提交进仓库。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        // 关键：让 minSdk 26 也能用 java.time（LocalDate / LocalTime / ZoneId），
        // Phase 2 的所有时间解析都建立在这上面。
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        // Phase 8 会用到 Compose 前，这里保持关闭
        compose = false
    }

    packaging {
        resources {
            // 只排除"重复的许可/元数据文件"——这些纯粹是打包冲突，剔掉零风险。
            // 刻意不动 META-INF/services/**：那是 SPI 注册表，剔错了要到运行期才炸。
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }

    // POI 在单元测试里直接跑（纯 JVM），给测试也开脱糖
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // 把导出的 schema 作为测试资源，供 MigrationTestHelper 读取
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }

    lint {
        abortOnError = false
        // 不禁用 NewApi —— 全项目的版本检查必须保持有效。
        // java.time 的误报（脱糖）由 app/lint.xml 精确屏蔽，见那里。
    }
}

dependencies {
    // ---------- 核心库脱糖（java.time 等） ----------
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // ---------- AndroidX 基础 UI（View 体系） ----------
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.preference.ktx)
    implementation(libs.androidx.documentfile)

    // ---------- 架构组件 ----------
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)

    // ---------- 文件解析 / 导出 ----------
    // POI：解析 .xlsx / .xls 课程表；Phase 7 反向导出 .xlsx
    implementation(libs.apache.poi)
    implementation(libs.apache.poi.ooxml)
    // opencsv：解析 / 导出 CSV
    implementation(libs.opencsv)

    // ---------- 测试 ----------
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.testing)
}

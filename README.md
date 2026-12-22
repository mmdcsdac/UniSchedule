# UniSchedule 2.0

以课表为时间底座的离线优先 Android 课表 App。包名 `com.unischedule`，versionCode 11 / versionName 2.0。无账号、无云端，数据全部保存在本机。

## 功能主线

- **课表与时间**：周课表网格，支持通用表格导入（按列角色映射 + 表头指纹复用）与平滑切周；教务在线抓取仅适配 `hub.hust.edu.cn`，支持第二套 HUB JSON 接口配置。
- **待办与空档**：待办按课表空档提醒，课程闹钟支持响铃前数据库复核；支持「日程」起止时间上课表与截止时间虚线；桌面提供待办、今日课程、刷题三个标准组件。
- **随手复习**：AI 题库 JSON 导入（`schema_version=3`），SM-2 间隔重复，复习优先级 = 到期分 × 课程权重 × 考试权重，出题边界限定在「已学课时 + 1」。
- **个性与扩展**：锁屏复习、应用锁、主题、笔记与资料导出。

## 构建

需要 Android SDK 与 JDK 17。本机 `local.properties`（SDK 路径）已加入 `.gitignore`，不入库。

```
./gradlew assembleDebug
./gradlew assembleRelease
./gradlew testDebugUnitTest
```

`gradle.properties` 中 `org.gradle.offline=true` 是本机离线构建设置；换机后按需删除。

## 版本更新说明

- [版本更新说明-20261222.md](docs/版本更新说明-20261222.md) — 2.0 本轮改动、验证结果与已知边界。
- [UniSchedule-体验优化报告-20261222.md](docs/UniSchedule-体验优化报告-20261222.md) — 三桌面组件、华科网页导入第二套配置、待办日程联动与 vivo 风格紧凑布局的完整取证记录。

## 目录

- `app/src/main/java/com/unischedule` — 主源码。复习模块在 `review/`，课表与排期在 `ui/timetable/`。
- `docs/` — 版本更新说明、体验优化报告、产品功能介绍、交接说明、复习实现说明、题库 schema 与样例。
- `intro_assets/` — 产品介绍配图（本仓库未纳入）。

## 已知边界

- release 构建沿用 debug 签名，可安装验收，不可上架。上架前需换正式密钥。
- 教务抓取只适配 `hub.hust.edu.cn`；锁屏/后台行为因 ROM 而异（vivo `fast_freezer` 会冻结广播，需用户开自启动与后台高耗电）。
- 应用锁不是安全防护；无云同步，换机丢数据。

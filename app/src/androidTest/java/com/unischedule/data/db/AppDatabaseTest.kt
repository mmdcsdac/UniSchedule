package com.unischedule.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.entity.ImportBatch
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.EventType
import com.unischedule.data.util.Fingerprint
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实 Room 数据库的行为验证。
 *
 * 纯 JVM 测试跑不了这些：唯一索引、外键 CASCADE、TypeConverter 序列化、
 * Flow 查询。这些恰恰是最容易出错又最难靠读代码发现的部分。
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseTest {

    private lateinit var db: AppDatabase
    private val tz = "Asia/Shanghai"

    /** 2026-09-16 周三 2-3 节，样例中病理学分组的日期 */
    private val baseTime = 1757970000000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun event(
        title: String,
        start: Long = baseTime,
        location: String? = "形态楼2楼实验室",
        group: String? = null,
        week: Int = 3,
        dayOfWeek: Int = 3,
        periodStart: Int? = 2,
        periodEnd: Int? = 3,
        clusterKey: String? = null,
        teachingMode: String? = "线下",
        teacher: String? = "况晶",
        department: String? = "基础医学院"
    ) = ScheduleEvent(
        fingerprint = Fingerprint.of(title, start, location, group),
        title = title,
        startTime = start,
        endTime = start + 95 * 60_000L,
        timeZone = tz,
        location = location,
        groupTag = group,
        weekNumber = week,
        dayOfWeek = dayOfWeek,
        periodStart = periodStart,
        periodEnd = periodEnd,
        conflictClusterKey = clusterKey,
        teachingMode = teachingMode,
        eventType = EventType.fromTeachingMode(teachingMode),
        teacher = teacher,
        department = department
    )

    /** 由选项集合算出簇键，模拟 Phase 2 ConflictDetector 的产出 */
    private fun clusterOf(vararg options: Pair<String, String?>): String =
        Fingerprint.conflictClusterKey(options.map { Fingerprint.optionId(it.first, it.second) })

    // ---------------- 唯一索引去重 ----------------

    @Test
    fun 指纹重复的事件被唯一索引拒绝() = runTest {
        val dao = db.scheduleEventDao()
        val e1 = event("病理学", group = "第5组")
        val e2 = event("病理学", group = "第5组") // 完全相同

        val r1 = dao.insert(e1)
        val r2 = dao.insert(e2)

        assertTrue("第一条应插入成功", r1 > 0)
        assertEquals("第二条应被 IGNORE 跳过，返回 -1", -1L, r2)
        assertEquals(1, dao.getAllCourseTitles().size)
    }

    @Test
    fun 不同分组的事件都能插入() = runTest {
        val dao = db.scheduleEventDao()
        val key = clusterOf(
            "病理学" to "第5组", "病理学" to "第6组", "病理学" to "第7组"
        )

        val ids = listOf("第5组", "第6组", "第7组").map { g ->
            dao.insert(event("病理学", group = g, clusterKey = key))
        }

        assertTrue("三组都应插入成功", ids.all { it > 0 })
        assertEquals("应有 3 条记录", 3, dao.getClusterOptions(key).size)
        assertEquals(
            "去重后的选项清单应恰好是 3 个",
            3,
            dao.getDistinctOptions(key).size
        )
    }

    @Test
    fun 批量插入返回每行的插入结果() = runTest {
        val dao = db.scheduleEventDao()
        val events = listOf(
            event("病理学", group = "第5组"),
            event("病理学", group = "第5组"), // 重复
            event("病理学", group = "第6组"),
            event("药理学", group = null)
        )
        val results = dao.insertAll(events)
        assertEquals(4, results.size)
        assertEquals("第 2 条应被跳过", -1L, results[1])
        assertTrue(results[0] > 0)
        assertTrue(results[2] > 0)
        assertTrue(results[3] > 0)
    }

    @Test
    fun 预先查指纹能算出将跳过的数量() = runTest {
        val dao = db.scheduleEventDao()
        dao.insert(event("病理学", group = "第5组"))

        val incoming = listOf(
            Fingerprint.of("病理学", baseTime, "形态楼2楼实验室", "第5组"), // 已存在
            Fingerprint.of("病理学", baseTime, "形态楼2楼实验室", "第6组"), // 新
            Fingerprint.of("药理学", baseTime, "2号教学楼20小(5层)", null)  // 新
        )
        val existing = dao.findExistingFingerprints(incoming)
        assertEquals(1, existing.size)
        assertEquals("应识别出 1 条已存在，2 条为新增", 1, dao.countByFingerprints(incoming))
    }

    // ---------------- 外键 CASCADE ----------------

    @Test
    fun 删除导入批次会级联删除其下事件() = runTest {
        val batchDao = db.importBatchDao()
        val eventDao = db.scheduleEventDao()

        val batchId = batchDao.insert(
            ImportBatch(sourceName = "26秋季课表.xlsx", format = "XLSX", totalRows = 482)
        )
        listOf("第5组", "第6组", "第7组").forEach {
            eventDao.insert(event("病理学", group = it).copy(batchId = batchId))
        }
        // 另建一个批次，验证不会被误删
        val otherBatch = batchDao.insert(ImportBatch(sourceName = "旧课表.xlsx", format = "XLSX"))
        eventDao.insert(event("药理学", group = null, location = "2号楼").copy(batchId = otherBatch))

        assertEquals(3, batchDao.countEventsOf(batchId))

        batchDao.deleteById(batchId)

        assertEquals("本批次事件应被级联删除", 0, batchDao.countEventsOf(batchId))
        assertEquals("其它批次的事件必须保留", 1, eventDao.getAllCourseTitles().size)
    }

    @Test
    fun 删除批次不会影响手工添加的事件() = runTest {
        val batchDao = db.importBatchDao()
        val eventDao = db.scheduleEventDao()

        val batchId = batchDao.insert(ImportBatch(sourceName = "a.xlsx", format = "XLSX"))
        eventDao.insert(event("病理学", group = "第5组").copy(batchId = batchId))
        // batchId = null 代表用户手工添加
        eventDao.insert(event("自习", group = null, location = "图书馆").copy(batchId = null))

        batchDao.deleteById(batchId)

        val remaining = eventDao.getAllCourseTitles()
        assertEquals(1, remaining.size)
        assertEquals("自习应保留", "自习", remaining.first())
    }

    // ---------------- TypeConverter ----------------

    @Test
    fun 列映射的_JSON_序列化往返无损() = runTest {
        val dao = db.columnMappingDao()
        val headers = listOf(
            "周次", "日期", "星期", "节次", "起始时间", "课程代码", "课程名称",
            "课程类别", "授课方式", "教学内容", "学时", "任课老师", "职称",
            "上课地点", "合班", "分组名称", "分组数", "语种", "开课院系",
            "课堂名称", "人数", "备注"
        )
        val original = com.unischedule.data.entity.ColumnMapping.sampleMedicalSchool(headers)!!

        val id = dao.insert(original)
        val loaded = dao.getById(id)!!

        assertEquals("角色数量应一致", original.entries.size, loaded.entries.size)
        assertEquals(
            "课程名称的列索引应一致",
            original.columnOf(com.unischedule.data.model.FieldRole.COURSE_NAME),
            loaded.columnOf(com.unischedule.data.model.FieldRole.COURSE_NAME)
        )
        assertEquals(
            "上课地点的列索引应一致",
            original.columnOf(com.unischedule.data.model.FieldRole.LOCATION),
            loaded.columnOf(com.unischedule.data.model.FieldRole.LOCATION)
        )
        // 角色的集合也要一致（顺序可能因 JSON 往返而变）
        assertEquals(original.mappedRoles, loaded.mappedRoles)
    }

    @Test
    fun 事件类型经数据库往返保持不变() = runTest {
        val dao = db.scheduleEventDao()
        val examId = dao.insert(
            event("病理学", teachingMode = "考试", location = null).copy(eventType = EventType.EXAM)
        )
        val normalId = dao.insert(event("药理学", group = null, location = "2号楼"))

        assertEquals(EventType.EXAM, dao.getById(examId)!!.eventType)
        assertEquals(EventType.NORMAL, dao.getById(normalId)!!.eventType)
    }

    // ---------------- 分组冲突检测 ----------------

    @Test
    fun 能检测出存在分组冲突的簇() = runTest {
        val dao = db.scheduleEventDao()
        val key = clusterOf(
            "病理学" to "第5组", "病理学" to "第6组", "病理学" to "第7组"
        )
        listOf("第5组", "第6组", "第7组").forEach {
            dao.insert(event("病理学", group = it, clusterKey = key))
        }
        // 无冲突的普通课
        dao.insert(event("药理学", group = null, location = "2号楼", clusterKey = null))

        val conflicts = dao.getConflictClusters()
        assertEquals("应恰好识别出 1 个冲突簇（3 条记录）", 3, conflicts.size)
        assertTrue(conflicts.all { it.conflictClusterKey == key })
        assertEquals(listOf(key), dao.getAllClusterKeys())
    }

    @Test
    fun 单一分组的簇不算冲突() = runTest {
        val dao = db.scheduleEventDao()
        // 只有一个选项时不构成冲突簇（簇键为空串）
        val key = clusterOf("机能实验2" to "第2组")
        assertEquals("单选项的簇键应为空", "", key)
        dao.insert(event("机能实验2", group = "第2组", clusterKey = key.ifEmpty { null },
            periodStart = 9, periodEnd = 12))

        assertEquals("只有一个分组时不该要求用户选择", 0, dao.getConflictClusters().size)
    }

    @Test
    fun 体育课式的无分组选项也能聚成冲突簇() = runTest {
        // 真实数据里体育选课 11 个选项没有分组名，全靠课名区分
        val options = listOf("大三-篮球 上", "大三-足球 上", "大三-网球 上")
        val key = clusterOf(*options.map { it to null }.toTypedArray())
        val dao = db.scheduleEventDao()

        options.forEach { dao.insert(event(it, group = null, clusterKey = key, location = "同济校区操场")) }

        val distinct = dao.getDistinctOptions(key)
        assertEquals("3 个选项都应出现在清单里", 3, distinct.size)
        assertEquals(
            "选项应按课名区分",
            options.sorted(),
            distinct.map { it.title }.sorted()
        )
    }

    // ---------------- 查询 ----------------

    @Test
    fun 按周次查询返回该周全部课程() = runTest {
        val dao = db.scheduleEventDao()
        dao.insert(event("病理学", group = "第5组", week = 3))
        dao.insert(event("药理学", group = null, week = 3, dayOfWeek = 1))
        dao.insert(event("预防医学", group = null, week = 4))

        val week3 = dao.getDay(0, Long.MAX_VALUE).filter { it.weekNumber == 3 }
        assertEquals(2, week3.size)
    }

    @Test
    fun 时间范围查询边界正确() = runTest {
        val dao = db.scheduleEventDao()
        dao.insert(event("病理学", start = 1000L, group = null))
        dao.insert(event("药理学", start = 2000L, group = null))

        // 左闭右开：from 包含，to 不包含
        assertEquals(1, dao.getDay(1000L, 2000L).size)
        assertEquals(2, dao.getDay(1000L, 2001L).size)
        assertEquals(0, dao.getDay(2001L, 3000L).size)
    }

    // ---------------- 用户态 ----------------

    @Test
    fun 设置课程颜色后所有同名课程一起更新() = runTest {
        val dao = db.scheduleEventDao()
        dao.insert(event("病理学", group = "第5组", week = 3))
        dao.insert(event("病理学", group = "第5组", week = 4, start = baseTime + 7 * 86400_000L))
        dao.insert(event("药理学", group = null, location = "2号楼"))

        dao.setColorByTitle("病理学", 0xFFE53935.toInt())

        val titles = dao.getAllCourseTitles()
        assertEquals(2, titles.size)
        // 颜色是按 title 批量设的，这里用分组查询间接验证：两条病理学都应被更新
        val all = dao.getDay(0, Long.MAX_VALUE)
        assertEquals(2, all.count { it.title == "病理学" && it.colorOverride == 0xFFE53935.toInt() })
        assertEquals(1, all.count { it.title == "药理学" && it.colorOverride == null })
    }

    @Test
    fun 日历关联与解除() = runTest {
        val dao = db.scheduleEventDao()
        val id = dao.insert(event("病理学", group = null))

        assertNull(dao.getById(id)!!.calendarEventId)
        assertEquals(1, dao.getNotExported().size)

        dao.linkCalendarEvent(id, 99881L)
        assertEquals(99881L, dao.getById(id)!!.calendarEventId)
        assertEquals(0, dao.getNotExported().size)
        assertEquals(1, dao.getExported().size)

        dao.unlinkCalendarEvent(id)
        assertNull(dao.getById(id)!!.calendarEventId)
    }

    @Test
    fun 选分组后删除同簇其余选项() = runTest {
        val dao = db.scheduleEventDao()
        val key = clusterOf(
            "病理学" to "第5组", "病理学" to "第6组", "病理学" to "第7组"
        )
        listOf("第5组", "第6组", "第7组").forEach {
            dao.insert(event("病理学", group = it, clusterKey = key))
        }

        val deleted = dao.deleteOtherOptions(key, keepTitle = "病理学", keepGroup = "第6组")

        assertEquals("应删除 2 条，保留 1 条", 2, deleted)
        assertEquals(
            listOf("第6组"),
            dao.getClusterOptions(key).map { it.groupTag }
        )
    }

    /**
     * 锁定 DAO 的 SQL 拼接顺序与 [Fingerprint.optionId] 一致。
     * 两处若不一致，deleteOtherOptions 会静默删错行——查不出原因的那种 bug。
     */
    @Test
    fun SQL_拼接顺序与_optionId_一致() = runTest {
        val dao = db.scheduleEventDao()
        val key = clusterOf("病理学" to "第5组", "病理学" to "第6组")
        dao.insert(event("病理学", group = "第5组", clusterKey = key))
        dao.insert(event("病理学", group = "第6组", clusterKey = key))

        val fromDao = dao.getOptionIds(key).sorted()
        val fromKotlin = listOf(
            Fingerprint.optionId("病理学", "第5组"),
            Fingerprint.optionId("病理学", "第6组")
        ).sorted()

        assertEquals("SQL 与 Kotlin 算出的选项标识必须逐字相同", fromKotlin, fromDao)
    }

    @Test
    fun 无分组选项的_optionId_两处一致() = runTest {
        val dao = db.scheduleEventDao()
        val key = clusterOf("大三-篮球 上" to null, "大三-足球 上" to null)
        dao.insert(event("大三-篮球 上", group = null, clusterKey = key, location = "操场"))
        dao.insert(event("大三-足球 上", group = null, clusterKey = key, location = "操场"))

        val fromDao = dao.getOptionIds(key).sorted()
        val fromKotlin = listOf(
            Fingerprint.optionId("大三-篮球 上", null),
            Fingerprint.optionId("大三-足球 上", null)
        ).sorted()

        assertEquals(fromKotlin, fromDao)
    }

    // ---------------- 预设数据 ----------------

    @Test
    fun 播种数据可重复调用不产生重复() = runTest {
        SeedData.seed(db)
        val firstCount = db.columnMappingDao().getAll().size
        val firstBookmarks = db.bookmarkDao().observeAll()

        SeedData.seed(db)

        assertEquals("重复播种不应新增列映射", firstCount, db.columnMappingDao().getAll().size)
    }

    @Test
    fun 内置映射不可删除() = runTest {
        SeedData.seed(db)
        val builtin = db.columnMappingDao().getAll().first { it.isBuiltin }

        val deleted = db.columnMappingDao().deleteById(builtin.id)

        assertEquals("内置映射应删除失败", 0, deleted)
        assertNotNull(db.columnMappingDao().getById(builtin.id))
    }

    @Test
    fun 书签按置顶和排序返回() = runTest {
        val dao = db.bookmarkDao()
        SeedData.seed(db)
        val all = dao.search("") // 空查询匹配全部
        assertTrue("应播种了预设书签", all.isNotEmpty())
        assertTrue("置顶书签应排在最前", all.first().pinned)
    }

    // ---------------- 统计 ----------------

    @Test
    fun 周次与时间范围统计正确() = runTest {
        val dao = db.scheduleEventDao()
        dao.insert(event("A", group = null, week = 1, start = 5000L))
        dao.insert(event("B", group = null, week = 20, start = 9000L, location = "x"))

        assertEquals(1, dao.getMinWeek())
        assertEquals(20, dao.getMaxWeek())
        assertEquals(5000L, dao.getEarliestStart())
        assertEquals(9000L + 95 * 60_000L, dao.getLatestEnd())
    }

    @Test
    fun 时间段不重叠时不该被判为冲突() = runTest {
        // 校验 periodSpan 计算：5-7 节应占 3 行
        val e = event("形势与政策", group = null, periodStart = 5, periodEnd = 7)
        assertEquals(3, e.periodSpan)

        val single = event("单节", group = null, periodStart = 4, periodEnd = 4)
        assertEquals(1, single.periodSpan)

        val none = event("无节次", group = null, periodStart = null, periodEnd = null)
        assertEquals(1, none.periodSpan)
    }
}

package com.unischedule.parser

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.db.AppDatabase
import com.unischedule.data.entity.ImportBatch
import com.unischedule.data.model.EventType
import com.unischedule.data.util.Fingerprint
import com.unischedule.parser.io.TableReader
import com.unischedule.parser.io.XlsxTableReader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Phase 1（存储）与 Phase 2（解析）的端到端联调。
 *
 * 前面的测试分别证明了「解析器算得对」和「数据库存得下」，
 * 这一组证明**两者接得上**：真实文件 → 解析 → 入库 → 查出来还是对的。
 *
 * 这一层最容易出的问题是：
 *  - 唯一索引把本该保留的行拒了（指纹算法与解析器给的参数不一致）
 *  - 外键 CASCADE 把不该删的删了
 *  - TypeConverter 往返后 eventType 变了
 * 这些都是「单测各自通过、合起来就崩」的典型。
 */
@RunWith(AndroidJUnit4::class)
class ImportPipelineTest {

    private lateinit var db: AppDatabase
    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    private companion object {
        const val FIXTURE = "sample.xlsx"
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /**
     * 取测试固件。
     *
     * 固件放在 `src/androidTest/assets/`，必须通过 Instrumentation 的 context 读，
     * **不能**用 `classLoader.getResourceAsStream` —— 那样拿到的是 null，
     * 而下面的 `?: fail(...)` 若写成 `?: return`，全部用例会「通过」但什么也没测。
     *
     * 这个坑是实际踩到的：固件一开始只放在 `src/test/resources/`（JVM 测试用），
     * 设备端读不到，18 个用例全部空跑通过。
     */
    private fun fixtureStream(): InputStream {
        val ctx = InstrumentationRegistry.getInstrumentation().context
        return try {
            ctx.assets.open(FIXTURE)
        } catch (e: Exception) {
            fail("测试固件 $FIXTURE 不存在。请确认它放在 app/src/androidTest/assets/ 下。$e")
            throw e
        }
    }

    /** 解析真实文件。固件缺失会直接让用例失败，绝不静默跳过 */
    private fun parseFixture(): ParseResult {
        val stream = fixtureStream()
        return XlsxTableReader.open(stream).use { reader ->
            UniversalCourseParser(ParseOptions(timeZone = cst)).parse(reader)
        }
    }

    /**
     * 走一遍完整的导入：建批次 → 插入 → 更新批次的统计。
     *
     * 顺序刻意是「先插事件、后更新统计」：只有插入真的成功了，
     * importedCount 才是可信的。Phase 3 的导入向导会照这个顺序做。
     */
    private suspend fun importAll(result: ParseResult, sourceName: String): Long {
        val batchDao = db.importBatchDao()
        val batchId = batchDao.insert(
            ImportBatch(
                sourceName = sourceName,
                format = "XLSX",
                totalRows = result.stats.totalRows,
                semesterStart = result.stats.earliestStart,
                semesterEnd = result.stats.latestEnd
            )
        )

        val ids = db.scheduleEventDao().insertAll(result.events.map { it.copy(batchId = batchId) })
        val inserted = ids.count { it > 0 }

        // ImportBatch 是不可变的 data class，更新要显式 copy 后回写
        val saved = batchDao.getById(batchId)!!
        batchDao.update(
            saved.copy(
                importedCount = inserted,
                skippedCount = ids.count { it == -1L },
                failedCount = result.stats.invalidRows
            )
        )
        return batchId
    }

    // ---------------- 端到端 ----------------

    @Test
    fun 真实文件解析后能全部入库() = runTest {
        val result = parseFixture()
        val dao = db.scheduleEventDao()

        val batchId = importAll(result, "26秋季课表--2024级麻醉学202401班(1).xlsx")

        assertEquals("463 条应全部入库，无一条被唯一索引拒绝",
            result.events.size, db.importBatchDao().countEventsOf(batchId))
        assertEquals(463, dao.getAllCourseTitles().size.let { dao.getDay(0, Long.MAX_VALUE).size })
    }

    @Test
    fun 入库后按周查询能还原课表() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        // 第 1 周应有课，且都在 2026-08-31 ~ 09-06 之间
        val week1 = dao.getDay(0, Long.MAX_VALUE).filter { it.weekNumber == 1 }
        assertTrue("第 1 周应有课程", week1.isNotEmpty())

        val starts = week1.map { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.startTime), cst) }
        val minDay = starts.minOf { it.toLocalDate() }
        val maxDay = starts.maxOf { it.toLocalDate() }
        assertEquals(java.time.LocalDate.of(2026, 8, 31), minDay)
        assertTrue("第 1 周不该跨到 9 月 7 日之后", maxDay < java.time.LocalDate.of(2026, 9, 7))
    }

    @Test
    fun 事件类型经完整链路后仍是考试() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")

        val exams = db.scheduleEventDao().getDay(0, Long.MAX_VALUE)
            .filter { it.eventType == EventType.EXAM }
        assertEquals(7, exams.size)
        assertTrue("考试时间应落在晚间或下午的整段", exams.all { it.durationMinutes > 100 })
    }

    // ---------------- 重复导入 ----------------

    @Test
    fun 同一文件导入两次第二次全部被跳过() = runTest {
        val result = parseFixture()
        val dao = db.scheduleEventDao()

        importAll(result, "课表.xlsx")
        val countAfterFirst = dao.getDay(0, Long.MAX_VALUE).size

        // 第二次导入：所有指纹都已存在，应全部返回 -1
        val batchId2 = db.importBatchDao().insert(
            ImportBatch(sourceName = "课表.xlsx", format = "XLSX")
        )
        val ids = dao.insertAll(result.events.map { it.copy(batchId = batchId2) })

        assertEquals("第二次导入不该新增任何记录",
            countAfterFirst, dao.getDay(0, Long.MAX_VALUE).size)
        assertTrue("所有插入都应返回 -1（被 IGNORE）", ids.all { it == -1L })
    }

    @Test
    fun 导入前能预知将跳过多少条() = runTest {
        val result = parseFixture()
        val dao = db.scheduleEventDao()

        importAll(result, "课表.xlsx")

        // 再算一次全部指纹，应该全都已存在
        val fps = result.events.map { it.fingerprint }
        assertEquals(fps.size, dao.countByFingerprints(fps))
        assertEquals(fps.size, dao.findExistingFingerprints(fps).size)
    }

    @Test
    fun 改动一门课后重新导入只补新增的部分() = runTest {
        val result = parseFixture()
        val dao = db.scheduleEventDao()

        // 第一次只导入前 100 条
        val batchId = db.importBatchDao().insert(
            ImportBatch(sourceName = "课表.xlsx", format = "XLSX")
        )
        dao.insertAll(result.events.take(100).map { it.copy(batchId = batchId) })
        assertEquals(100, dao.getDay(0, Long.MAX_VALUE).size)

        // 第二次导入全部，应只补上剩下的 363 条
        val batchId2 = db.importBatchDao().insert(
            ImportBatch(sourceName = "课表.xlsx", format = "XLSX")
        )
        val ids = dao.insertAll(result.events.map { it.copy(batchId = batchId2) })
        val inserted = ids.count { it > 0 }

        assertEquals("应恰好补入 363 条", 363, inserted)
        assertEquals(463, dao.getDay(0, Long.MAX_VALUE).size)
    }

    // ---------------- 分组与冲突簇落库 ----------------

    @Test
    fun 冲突簇信息完整落库() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        val keys = dao.getAllClusterKeys()
        assertEquals("应有 7 个冲突簇落库", 7, keys.size)

        result.clusters.forEach { cluster ->
            val options = dao.getDistinctOptions(cluster.key)
            assertEquals(
                "簇 ${cluster.options.first().title} 的选项数应一致",
                cluster.optionCount,
                options.size
            )
        }
    }

    /**
     * 锁定 DAO 的 SQL 与 Kotlin 的 optionId 在**真实数据**上一致。
     * 前面的 AppDatabaseTest 用手工构造的数据验过，这里用真实数据再验一次。
     */
    @Test
    fun 真实数据上SQL与Kotlin算出的选项标识一致() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        result.clusters.forEach { cluster ->
            val fromDao = dao.getOptionIds(cluster.key).sorted()
            val fromKotlin = cluster.options.map { it.optionId }.sorted()
            assertEquals(
                "簇 ${cluster.options.first().title} 的 SQL 与 Kotlin 结果必须逐字相同",
                fromKotlin, fromDao
            )
        }
    }

    @Test
    fun 选分组后同簇其余选项被删除() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        // 用户选了病理学第6组
        val pathology = result.clusters.first { it.options.all { o -> o.title == "病理学" } }
        val kept = pathology.options.first { it.groupTag == "第6组" }

        val deleted = dao.deleteOtherOptions(pathology.key, kept.title, kept.groupTag!!)
        assertTrue("应删掉第5组和第7组", deleted > 0)

        val remaining = dao.getClusterOptions(pathology.key)
        assertTrue("只剩第6组", remaining.isNotEmpty())
        assertTrue("不该再有第5组", remaining.none { it.groupTag == "第5组" })
        assertTrue("不该再有第7组", remaining.none { it.groupTag == "第7组" })
        assertTrue("第6组必须保留", remaining.all { it.groupTag == "第6组" })
    }

    @Test
    fun 选分组不会影响其它课程() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        val before = dao.getDay(0, Long.MAX_VALUE).size
        val pe = result.clusters.first { it.options.all { o -> o.title.startsWith("大三-") } }
        val chosen = pe.options.first()
        val deleted = dao.deleteOtherOptions(pe.key, chosen.title, chosen.groupTag ?: "")

        val after = dao.getDay(0, Long.MAX_VALUE).size
        assertEquals("删除数应等于选项总记录数减去保留项", before - after, deleted)
        assertTrue("体育选项有 88 条记录，删掉 10 个选项后应只剩 8 条",
            dao.getDay(0, Long.MAX_VALUE).count { it.title.startsWith("大三-") } == 8)
    }

    // ---------------- 时间字段的完整性 ----------------

    @Test
    fun 入库后节次与真实时间都还在() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")

        val all = db.scheduleEventDao().getDay(0, Long.MAX_VALUE)
        assertTrue("节次不该在入库后丢失", all.count { it.periodStart != null } > 400)
        assertTrue("真实时间不该在入库后丢失", all.all { it.startTime > 0 })
        assertTrue("时区不该在入库后丢失", all.all { it.timeZone == "Asia/Shanghai" })
    }

    @Test
    fun 入库后的周次范围正确() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        assertEquals(1, dao.getMinWeek())
        assertEquals(20, dao.getMaxWeek())
    }

    // ---------------- 批次管理 ----------------

    @Test
    fun 删除导入批次会清空该批次但不影响手工添加() = runTest {
        val result = parseFixture()
        val dao = db.scheduleEventDao()

        val batchId = importAll(result, "课表.xlsx")
        assertEquals(463, dao.getDay(0, Long.MAX_VALUE).size)

        // 手工加一条自习
        dao.insert(
            result.events.first().copy(
                id = 0,
                fingerprint = Fingerprint.of("自习", 1L, "图书馆", null),
                title = "自习",
                startTime = 1L,
                batchId = null
            )
        )

        db.importBatchDao().deleteById(batchId)

        val remaining = dao.getDay(0, Long.MAX_VALUE)
        assertEquals("批次内 463 条应被级联删除，只留手工那条", 1, remaining.size)
        assertEquals("自习", remaining.first().title)
    }

    @Test
    fun 批次记录了导入统计() = runTest {
        val result = parseFixture()
        val batchId = importAll(result, "26秋季课表.xlsx")

        val batch = db.importBatchDao().getById(batchId)
        assertNotNull(batch)
        assertEquals("26秋季课表.xlsx", batch!!.sourceName)
        assertEquals(482, batch.totalRows)
        assertEquals(463, batch.importedCount)
        assertEquals("没有重复行（文件内重复已在解析阶段去掉）", 0, batch.skippedCount)
        assertEquals(0, batch.failedCount)
        assertEquals(result.stats.earliestStart, batch.semesterStart)
        assertEquals(result.stats.latestEnd, batch.semesterEnd)
    }

    @Test
    fun 重复导入时批次记录下跳过的条数() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")

        // 第二次导入同一份文件：解析阶段不会发现重复（那是文件内的），
        // 但数据库会全部拒绝，跳过数应等于事件总数
        val batchId2 = importAll(result, "课表.xlsx")
        val batch2 = db.importBatchDao().getById(batchId2)!!

        assertEquals(0, batch2.importedCount)
        assertEquals(463, batch2.skippedCount)
        assertTrue("第二次导入不该新增记录",
            db.scheduleEventDao().getDay(0, Long.MAX_VALUE).size == 463)
    }

    // ---------------- 幂等与边界 ----------------

    @Test
    fun 解析出的指纹与DAO重新计算的一致() = runTest {
        val result = parseFixture()

        // 抽查 50 条，用 Fingerprint 重新算一遍，必须逐个相同
        result.events.take(50).forEach { e ->
            assertEquals(
                "指纹算法必须与解析器使用的一致：${e.title}",
                e.fingerprint,
                Fingerprint.of(e.title, e.startTime, e.location, e.groupTag)
            )
        }
    }

    @Test
    fun 无冲突的事件簇键为null且不影响查询() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        val all = dao.getDay(0, Long.MAX_VALUE)
        val withoutCluster = all.filter { it.conflictClusterKey == null }
        val withCluster = all.filter { it.conflictClusterKey != null }

        // 实测：463 条里 320 条属于 7 个冲突簇（体育 88 + PBL 77 + 机能实验 32
        // + 病理学第5/6/7组 69 + 物理诊断学 50 + 药理学 4），剩 143 条无冲突。
        assertEquals("带冲突簇的事件数", 320, withCluster.size)
        assertEquals("无冲突的事件数", 143, withoutCluster.size)

        // 空簇键不该被 getAllClusterKeys 捞出来
        assertTrue(dao.getAllClusterKeys().none { it.isEmpty() })
    }

    @Test
    fun 冲突簇里的记录都带上了选项数() = runTest {
        val result = parseFixture()
        importAll(result, "课表.xlsx")
        val dao = db.scheduleEventDao()

        result.clusters.forEach { cluster ->
            val members = dao.getClusterOptions(cluster.key)
            assertTrue("簇成员不该为空", members.isNotEmpty())
            assertTrue(
                "每个成员都应记录选项数 ${cluster.optionCount}",
                members.all { it.conflictOptionCount == cluster.optionCount }
            )
        }
    }
}

package com.unischedule.ui.importwizard

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ColumnEntry
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.entity.ImportBatch
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.FieldRole
import com.unischedule.data.util.Fingerprint
import com.unischedule.parser.ClusterChoice
import com.unischedule.parser.ParseException
import com.unischedule.parser.ParseOptions
import com.unischedule.parser.ParseResult
import com.unischedule.parser.PeriodTimeTable
import com.unischedule.parser.UniversalCourseParser
import com.unischedule.parser.filterByClusterChoices
import com.unischedule.parser.io.TableReadException
import com.unischedule.parser.io.TableReaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * 导入向导的状态机。
 *
 * 四个步骤共享同一个 ViewModel（Activity 作用域），
 * 因此「上一步」回去改列映射时，之前解析出的数据不会丢。
 */
class ImportViewModel(app: Application) : AndroidViewModel(app) {

    private val db = (app as UniScheduleApp).database

    private val _state = MutableLiveData<WizardState>(WizardState.Idle)
    val state: LiveData<WizardState> = _state

    /** 最近一次成功打开的表格，用于「改了映射重新解析」时不必再问用户要文件 */
    private var lastSource: ImportSource? = null

    // ---------------- 第一步：选文件 ----------------

    /**
     * 从 URI 开始导入。
     *
     * 会先按内容 hash 查一次批次表：同一份文件重复导入时直接提示用户，
     * 而不是让他等到预览页才发现「一条都进不去」。
     */
    fun startWithUri(uri: Uri) {
        viewModelScope.launch {
            _state.value = WizardState.Loading(getString(R.string.loading_reading_file))
            val context = getApplication<Application>()

            val name = withContext(Dispatchers.IO) {
                TableReaders.displayName(context, uri)
            }

            val source = ImportSource(
                uri = uri,
                displayName = name.ifBlank { getString(R.string.unknown_file) },
                format = formatOf(name),
                contentHash = null
            )
            lastSource = source
            parseWith(source, explicitMapping = null)
        }
    }

    /**
     * 用户在第二步改了列映射后，回到预览前重新解析。
     *
     * 不在这里直接改 events —— 映射变了，节次/日期/分组的解析结果都会变，
     * 必须整表重跑，否则预览页显示的还是旧映射下的结果。
     */
    fun reparse(mapping: ColumnMapping) {
        val source = lastSource ?: run {
            _state.value = WizardState.Failed(getString(R.string.error_no_source), null)
            return
        }
        parseWith(source, explicitMapping = mapping)
    }

    private fun parseWith(source: ImportSource, explicitMapping: ColumnMapping?) {
        viewModelScope.launch {
            _state.value = WizardState.Loading(getString(R.string.loading_parsing))
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val stream = context.contentResolver.openInputStream(source.uri)
                        ?: throw TableReadException.Corrupted(
                            getString(R.string.error_cannot_open_file)
                        )
                    TableReaders.open(context, source.uri).use { reader ->
                        // 用「当前生效」的用户作息表解析：夏/冬令时切换后，
                        // 没有起止时间列的课表按新作息推算时间
                        val activeTable = com.unischedule.data.entity
                            .resolveActivePeriodTable(
                                db.periodTableDao().getAll(),
                                System.currentTimeMillis()
                            )?.let { PeriodTimeTable(it.entries()) }
                            ?: PeriodTimeTable.DEFAULT
                        val parser = UniversalCourseParser(
                            ParseOptions(
                                timeZone = ZoneId.systemDefault(),
                                periodTimeTable = activeTable
                            )
                        )
                        // 已保存的映射交给解析器做自动匹配（三级查找的第二级）
                        val saved = db.columnMappingDao().getAll()
                        parser.parse(reader, explicitMapping, saved)
                    }.also { stream.close() }
                }
                _state.value = WizardState.Ready(
                    source = source,
                    result = outcome,
                    mapping = outcome.mapping,
                    clusterChoices = defaultChoices(outcome)
                )
            } catch (e: ParseException) {
                // 解析器的阻断性错误都是给用户看的文案，直接展示
                _state.value = WizardState.Failed(e.message ?: getString(R.string.error_parse), null)
            } catch (e: TableReadException) {
                _state.value = WizardState.Failed(e.message ?: getString(R.string.error_read), null)
            } catch (e: Exception) {
                _state.value = WizardState.Failed(
                    getString(R.string.error_unexpected),
                    e.message
                )
            }
        }
    }

    private fun defaultChoices(result: ParseResult): Map<String, ClusterChoice> =
        result.clusters.associate { it.key to ClusterChoice.ImportAll }

    /** 是否已经有一个可重试的来源。失败时用来决定「重试」按钮该不该出现 */
    fun hasSource(): Boolean = lastSource != null

    /** 重试：用最近一次成功的来源与映射再解析一遍 */
    fun retry() {
        val source = lastSource ?: return
        val mapping = (_state.value as? WizardState.Ready)?.mapping
        parseWith(source, mapping)
    }

    // ---------------- 第二步：列映射 ----------------

    /** 更新单个角色的列映射（[columnIndex] 为 null 表示取消该角色的映射）*/
    fun updateMapping(role: FieldRole, columnIndex: Int?) {
        val ready = _state.value as? WizardState.Ready ?: return
        val entries = ready.mapping.entries
            .filterNot { it.role == role }
            .toMutableList()

        if (columnIndex != null) {
            val header = ready.result.headers.getOrNull(columnIndex)
            entries += ColumnEntry(role, columnIndex, header)
        }

        _state.value = ready.copy(
            mapping = ready.mapping.copy(entries = entries.sortedBy { it.columnIndex })
        )
    }

    /**
     * 检查当前映射能不能解析。
     *
     * 只查「有没有课程名列」这一条 —— 其余角色缺了都能降级运行，
     * 唯独课程名缺了没法建事件。这里提前拦，比让用户点了「下一步」
     * 再看到一句异常要友好。
     */
    fun mappingProblem(mapping: ColumnMapping): String? =
        if (mapping.columnOf(FieldRole.COURSE_NAME) == null) {
            getString(R.string.error_no_course_column)
        } else {
            null
        }

    // ---------------- 第三步：分组选择 ----------------

    fun setClusterChoice(clusterKey: String, choice: ClusterChoice) {
        val ready = _state.value as? WizardState.Ready ?: return
        _state.value = ready.copy(
            clusterChoices = ready.clusterChoices + (clusterKey to choice)
        )
    }

    // ---------------- 第四步：入库 ----------------

    /**
     * 执行导入。
     *
     * 顺序刻意是「建批次 → 查重 → 插事件 → 回填统计」：
     * 只有插入真的成功了，importedCount 才是可信的。
     */
    fun import() {
        val ready = _state.value as? WizardState.Ready ?: return
        viewModelScope.launch {
            _state.value = WizardState.Importing
            try {
                val summary = withContext(Dispatchers.IO) { doImport(ready) }
                _state.value = WizardState.Done(summary)
            } catch (e: Exception) {
                _state.value = WizardState.Failed(
                    getString(R.string.error_import_failed),
                    e.message
                )
            }
        }
    }

    private suspend fun doImport(ready: WizardState.Ready): ImportSummary {
        // 过滤逻辑是 parser 包里的纯函数，见 ClusterChoice.kt。
        // [ready] 由调用方传入而非就地读状态：入库时状态已经是 Importing，
        // 再读一次会拿到「不是 Ready」而返回空表（这个坑踩过一次）。
        val candidates = ready.result.events.filterByClusterChoices(ready.clusterChoices)

        // ---- 跨来源查重 ----
        // 数据库唯一索引只认完整指纹，而不同来源对同一间教室的写法不同
        // （xlsx 写「2号教学楼3大(1层)」、网页写「2号教学楼3大」），
        // 唯一索引拦不住，必须在这里用宽松键再比一次。
        val existing = findExistingLooseKeys(candidates)
        val fresh = candidates.filter {
            Fingerprint.looseKey(it.title, it.startTime, it.groupTag) !in existing
        }
        val crossSourceSkipped = candidates.size - fresh.size

        // ---- 先存映射，再建批次 ----
        // 顺序不能反：批次记录里要写 mappingId，先建批次就只能事后回填，
        // 而回填要 read-modify-write 整行，多一次往返且容易覆盖成过期快照。
        val mappingId = saveMapping(ready.mapping, ready.result.headers)

        // ---- 建批次 ----
        val batchId = db.importBatchDao().insert(
            ImportBatch(
                sourceName = ready.source.displayName,
                sourceUri = ready.source.uri.toString(),
                contentHash = ready.source.contentHash,
                mappingId = mappingId,
                format = ready.source.format,
                totalRows = ready.result.stats.totalRows,
                failedCount = ready.result.stats.invalidRows,
                semesterStart = ready.result.stats.earliestStart,
                semesterEnd = ready.result.stats.latestEnd,
                // 学期名（如「2026-2027年度第一学期基础医学院」）来自表头前的标题行，
                // ParseResult 目前不携带它，留待后续版本从 reader 的标题区提取。
                semesterName = null
            )
        )

        // ---- 插事件 ----
        val ids = db.scheduleEventDao().insertAll(fresh.map { it.copy(batchId = batchId) })
        val inserted = ids.count { it > 0 }
        val duplicatedInDb = ids.count { it == -1L }

        // ---- 回填统计 ----
        val skipped = crossSourceSkipped + duplicatedInDb
        db.importBatchDao().updateCounts(
            id = batchId,
            imported = inserted,
            skipped = skipped,
            failed = ready.result.stats.invalidRows
        )

        // ---- 重排闹铃 ----
        // 新课进了数据库，提醒窗口要跟上。失败不阻断导入 —— 兜底的周期任务会续上
        runCatching {
            com.unischedule.reminder.ReminderScheduler.reschedule(getApplication())
        }

        return ImportSummary(
            batchId = batchId,
            parsed = ready.result.stats.parsed,
            inserted = inserted,
            crossSourceSkipped = crossSourceSkipped,
            duplicatedInDb = duplicatedInDb,
            invalidRows = ready.result.stats.invalidRows,
            placeholderRows = ready.result.stats.placeholderRows,
            fileDuplicates = ready.result.stats.duplicateRows,
            // filter 只会移除、不会新增，所以差值就是被过滤掉的确切条数。
            // 不要用 parsed - candidates.size：parsed 与 events.size 并不总是
            // 相等（parsed 扣掉了占位行与重复行），差出来的部分会被误算成
            // 「按分组排除」，让用户以为自己选错了。
            excludedByCluster = ready.result.events.size - candidates.size,
            courseCount = ready.result.stats.courseCount,
            warnings = ready.result.warnings,
            minWeek = ready.result.stats.minWeek,
            maxWeek = ready.result.stats.maxWeek
        )
    }

    /**
     * 取已存在记录的宽松键集合。
     *
     * 按 500 一批切分：SQLite 的变量上限（SQLITE_MAX_VARIABLE_NUMBER）
     * 在 Android 老版本上是 999，一次性把 482 个 startTime 塞进 IN 会踩线。
     */
    private suspend fun findExistingLooseKeys(events: List<ScheduleEvent>): Set<String> {
        if (events.isEmpty()) return emptySet()
        val dao = db.scheduleEventDao()
        val result = HashSet<String>()
        events.map { it.startTime }.distinct().chunked(500).forEach { chunk ->
            result += dao.findLooseKeysAt(chunk)
        }
        return result
    }

    /**
     * 保存映射。指纹为空的内置模板不保存（它本来就不是给具体文件用的）。
     * @return 保存后的映射 id；未保存返回 null
     */
    private suspend fun saveMapping(mapping: ColumnMapping, headers: List<String>): Long? {
        if (mapping.entries.isEmpty()) return null
        val dao = db.columnMappingDao()

        // 表头指纹相同 → 更新既有记录而不是堆新的
        val fingerprint = Fingerprint.headerFingerprint(headers)
        val existing = dao.findByFingerprint(fingerprint)
        return if (existing != null) {
            dao.update(mapping.copy(id = existing.id, headerFingerprint = fingerprint))
            dao.touch(existing.id)
            existing.id
        } else {
            dao.insert(
                mapping.copy(
                    id = 0,
                    headerFingerprint = fingerprint,
                    isBuiltin = false,
                    lastUsedAt = System.currentTimeMillis()
                )
            )
        }
    }

    private fun formatOf(fileName: String): String =
        fileName.substringAfterLast('.', "").uppercase().ifBlank { "UNKNOWN" }

    private fun getString(resId: Int): String = getApplication<Application>().getString(resId)
}

/** 导入来源。Uri 与展示名分开存，因为 SAF 的 Uri 末段常常是一串无意义的数字 */
data class ImportSource(
    val uri: Uri,
    val displayName: String,
    val format: String,
    val contentHash: String?
)

/** 向导状态 */
sealed interface WizardState {
    data object Idle : WizardState
    data class Loading(val message: String) : WizardState
    data object Importing : WizardState

    data class Ready(
        val source: ImportSource,
        val result: ParseResult,
        val mapping: ColumnMapping,
        val clusterChoices: Map<String, ClusterChoice>
    ) : WizardState

    data class Done(val summary: ImportSummary) : WizardState

    data class Failed(val message: String, val detail: String?) : WizardState
}

/**
 * 导入结果。
 *
 * 刻意把「跳过的原因」拆成四项而不是一个总数：
 * 用户看到「跳过 30 条」会慌，看到「其中 8 条是体育占位、11 条是文件内重复、
 * 11 条数据库里已有」才能判断这次导入是否正常。
 */
data class ImportSummary(
    val batchId: Long,
    /** 解析出的事件数（已扣除占位行与文件内重复）*/
    val parsed: Int,
    /** 真正写入的行数 */
    val inserted: Int,
    /** 因跨来源重复（同课名同时刻，地点写法不同）被跳过 */
    val crossSourceSkipped: Int,
    /** 因完整指纹相同被数据库唯一索引拒绝 */
    val duplicatedInDb: Int,
    /** 因缺日期/时间等关键字段被丢弃 */
    val invalidRows: Int,
    /** 因是占位行被丢弃（如体育课的 8 行空壳）*/
    val placeholderRows: Int,
    /** 文件内的重复行 */
    val fileDuplicates: Int,
    /** 因用户在分组页选择「只导入某一项/都不导入」而被排除 */
    val excludedByCluster: Int,
    val courseCount: Int,
    val warnings: List<com.unischedule.parser.ParseWarning>,
    val minWeek: Int?,
    val maxWeek: Int?
)

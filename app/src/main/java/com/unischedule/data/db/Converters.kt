package com.unischedule.data.db

import androidx.room.TypeConverter
import com.unischedule.data.entity.ColumnEntry
import com.unischedule.data.model.EventType
import com.unischedule.data.model.FieldRole
import org.json.JSONArray
import org.json.JSONObject

/**
 * Room 类型转换器。
 *
 * 用 Android 平台自带的 org.json 而非 Gson/Moshi：
 * 这两处序列化都很简单（枚举 + 两个字段的数组），
 * 为此多引一个 JSON 库不值得，也会拖慢编译。
 */
class Converters {

    // ---------------- EventType ----------------

    @TypeConverter
    fun eventTypeToString(value: EventType): String = value.name

    @TypeConverter
    fun stringToEventType(value: String): EventType =
        runCatching { EventType.valueOf(value) }.getOrDefault(EventType.NORMAL)

    // ---------------- List<ColumnEntry> ----------------

    @TypeConverter
    fun columnEntriesToJson(entries: List<ColumnEntry>): String {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("role", e.role.name)
                    put("columnIndex", e.columnIndex)
                    if (e.sourceHeader != null) put("sourceHeader", e.sourceHeader)
                }
            )
        }
        return arr.toString()
    }

    @TypeConverter
    fun jsonToColumnEntries(json: String?): List<ColumnEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val roleName = o.optString("role")
                val role = FieldRole.fromName(roleName) ?: return@mapNotNull null
                ColumnEntry(
                    role = role,
                    columnIndex = o.optInt("columnIndex", -1),
                    sourceHeader = o.optString("sourceHeader").takeIf { it.isNotEmpty() }
                )
            }
        }.getOrDefault(emptyList())
    }
}

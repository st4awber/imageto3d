package com.zhongguan.imageto3d.export

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 一条导出记录。 */
data class ExportRecord(
    /** 文件在 Downloads 下的显示路径。 */
    val displayPath: String,
    val bytes: Long,
    val format: String,
    /** Unix 毫秒。 */
    val timestamp: Long,
    /** 场景 / 模型。 */
    val mode: String,
)

/**
 * 导出历史。
 *
 * 用 DataStore + JSON 字符串而不是 Room：
 *  - 只需存最近 N 条，没有查询、关联、迁移需求
 *  - Room 要引入 KSP 注解处理器，构建时间与 APK 体积都会增加
 *  - 记录量级是「几条到几十条」，手写序列化完全够用
 *
 * **不依赖 `org.json`**：
 * `org.json` 在 JVM 单测里是 stub（"not mocked"），
 * 会把序列化逻辑锁死在仪器测试里。这里手写极简 JSON，
 * 零依赖、可单测、无需反射。
 */
class ExportHistory(private val context: Context) {

    private val store = context.exportHistoryStore

    val records: Flow<List<ExportRecord>> = store.data.map { prefs ->
        decode(prefs[KEY_RECORDS] ?: "")
    }

    suspend fun add(record: ExportRecord) {
        store.edit { prefs ->
            val old = decode(prefs[KEY_RECORDS] ?: "")
            val merged = (listOf(record) + old)
                .distinctBy { it.displayPath }
                .take(MAX_RECORDS)
            prefs[KEY_RECORDS] = encode(merged)
        }
    }

    suspend fun clear() {
        store.edit { it[KEY_RECORDS] = "" }
    }

    companion object {
        private const val MAX_RECORDS = 20

        /**
         * 序列化为 `[{...},{...}]`。
         *
         * 字段全部是数字或字符串，不做嵌套，因此无需完整 JSON 库。
         */
        fun encode(list: List<ExportRecord>): String {
            if (list.isEmpty()) return ""
            return list.joinToString(separator = ",", prefix = "[", postfix = "]") { r ->
                "{" +
                    "\"path\":" + quote(r.displayPath) + "," +
                    "\"bytes\":" + r.bytes + "," +
                    "\"format\":" + quote(r.format) + "," +
                    "\"ts\":" + r.timestamp + "," +
                    "\"mode\":" + quote(r.mode) +
                    "}"
            }
        }

        /** 默认值：缺字段时的回退。 */
        private const val DEFAULT_STRING = "?"

        /** 解析。任何异常都退回空列表，绝不抛给调用方。 */
        fun decode(raw: String): List<ExportRecord> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val out = ArrayList<ExportRecord>()
                var i = 0
                while (i < raw.length) {
                    val start = raw.indexOf('{', i)
                    if (start < 0) break
                    val end = findObjectEnd(raw, start)
                    if (end < 0) break
                    val obj = raw.substring(start + 1, end)
                    parseObject(obj)?.let { out.add(it) }
                    i = end + 1
                }
                out
            }.getOrDefault(emptyList())
        }

        /** 找到与 start 处 `{` 匹配的 `}`，跳过字符串内的括号。 */
        private fun findObjectEnd(s: String, start: Int): Int {
            var depth = 0
            var inStr = false
            var escaped = false
            var i = start
            while (i < s.length) {
                val c = s[i]
                when {
                    escaped -> escaped = false
                    c == '\\' && inStr -> escaped = true
                    c == '"' -> inStr = !inStr
                    inStr -> { }
                    c == '{' -> depth++
                    c == '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
                i++
            }
            return -1
        }

        private fun parseObject(body: String): ExportRecord? {
            val fields = HashMap<String, String>(8)
            var i = 0
            while (i < body.length) {
                val keyStart = body.indexOf('"', i)
                if (keyStart < 0) break
                val keyEnd = body.indexOf('"', keyStart + 1)
                if (keyEnd < 0) break
                val key = body.substring(keyStart + 1, keyEnd)
                val colon = body.indexOf(':', keyEnd)
                if (colon < 0) break

                var j = colon + 1
                while (j < body.length && body[j].isWhitespace()) j++
                if (j >= body.length) break

                if (body[j] == '"') {
                    val sb = StringBuilder()
                    var k = j + 1
                    var escaped = false
                    while (k < body.length) {
                        val c = body[k]
                        when {
                            escaped -> {
                                sb.append(
                                    when (c) {
                                        'n' -> '\n'
                                        't' -> '\t'
                                        'r' -> '\r'
                                        else -> c
                                    },
                                )
                                escaped = false
                            }
                            c == '\\' -> escaped = true
                            c == '"' -> break
                            else -> sb.append(c)
                        }
                        k++
                    }
                    fields[key] = sb.toString()
                    i = k + 1
                } else {
                    var k = j
                    while (k < body.length && body[k] != ',' && body[k] != '}') k++
                    fields[key] = body.substring(j, k).trim()
                    i = k + 1
                }
            }

            val path = fields["path"]?.takeIf { it.isNotBlank() } ?: return null
            return ExportRecord(
                displayPath = path,
                bytes = fields["bytes"]?.toLongOrNull() ?: 0L,
                format = fields["format"]?.takeIf { it.isNotBlank() } ?: DEFAULT_STRING,
                timestamp = fields["ts"]?.toLongOrNull() ?: 0L,
                mode = fields["mode"]?.takeIf { it.isNotBlank() } ?: DEFAULT_STRING,
            )
        }

        /** 转义双引号、反斜杠与控制字符。 */
        private fun quote(s: String): String {
            val sb = StringBuilder(s.length + 2)
            sb.append('"')
            for (c in s) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}

private val Context.exportHistoryStore by preferencesDataStore(name = "imageto3d_history")

private val KEY_RECORDS = stringPreferencesKey("records")

package com.aerolink.files

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class TransferStatus {
    COMPLETED,
    DECLINED,
    FAILED,
    CANCELLED,
}

data class TransferRecord(
    val id: String,
    val senderName: String,
    val fileNames: List<String>,
    val totalBytes: Long,
    val status: TransferStatus,
    val timestampMs: Long,
    val errorMessage: String? = null,
)

class TransferHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("aerolink_history", Context.MODE_PRIVATE)
    private val _records = MutableStateFlow(load())
    val records: StateFlow<List<TransferRecord>> = _records.asStateFlow()

    fun add(record: TransferRecord) {
        val updated = (listOf(record) + _records.value).take(MAX_RECORDS)
        _records.value = updated
        save(updated)
    }

    fun clear() {
        _records.value = emptyList()
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    private fun load(): List<TransferRecord> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val filesArr = o.optJSONArray("files") ?: JSONArray()
                TransferRecord(
                    id = o.getString("id"),
                    senderName = o.optString("sender", "Apple Device"),
                    fileNames = List(filesArr.length()) { j -> filesArr.getString(j) },
                    totalBytes = o.optLong("bytes", 0L),
                    status = runCatching {
                        TransferStatus.valueOf(o.optString("status", TransferStatus.FAILED.name))
                    }.getOrDefault(TransferStatus.FAILED),
                    timestampMs = o.optLong("ts", 0L),
                    errorMessage = o.optString("error").takeIf { it.isNotBlank() },
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save(records: List<TransferRecord>) {
        val arr = JSONArray()
        for (r in records) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("sender", r.senderName)
                    put("files", JSONArray(r.fileNames))
                    put("bytes", r.totalBytes)
                    put("status", r.status.name)
                    put("ts", r.timestampMs)
                    if (r.errorMessage != null) put("error", r.errorMessage)
                },
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    companion object {
        private const val KEY_HISTORY = "records_json"
        private const val MAX_RECORDS = 50
    }
}

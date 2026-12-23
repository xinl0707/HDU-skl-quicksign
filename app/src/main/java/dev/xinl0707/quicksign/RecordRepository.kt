package dev.xinl0707.quicksign

import android.content.Context
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** All record screens share one ordered queue. A pending insert survives Activity destruction. */
internal class RecordRepository(context: Context) {
    private val app = context.applicationContext
    private companion object {
        val worker = Executors.newSingleThreadExecutor()
        val dispatcher = worker.asCoroutineDispatcher()
    }

    fun save(record: SignRecord, failed: () -> Unit) {
        worker.execute {
            try {
                SignRecordStore(app).use { it.insert(record) }
                DebugLog.info("记录", "签到结果已保存")
            } catch (e: android.database.SQLException) {
                DebugLog.error("记录", "本地写入失败，请检查存储空间")
                android.os.Handler(app.mainLooper).post { failed() }
            }
        }
    }

    /** Both writes run on the same queue even if the WebView confirms before insert completes. */
    inner class Receipt {
        private var row: Long? = null
        fun write(result: SignRecord, failed: () -> Unit) {
            worker.execute {
                try {
                    SignRecordStore(app).use { store ->
                        val id = row
                        if (id == null) row = store.insert(result) else store.resolveUnknown(id, result)
                    }
                } catch (e: android.database.SQLException) {
                    android.os.Handler(app.mainLooper).post { failed() }
                }
            }
        }
    }

    suspend fun load(id: Long) = withContext(dispatcher) {
        SignRecordStore(app).use { it.get(id) }
    }

    suspend fun listAfterDeleting(id: Long?) = withContext(dispatcher) {
        SignRecordStore(app).use { store ->
            if (id != null) store.deleteRecord(id)
            groupRecords(store.summaries())
        }
    }
}

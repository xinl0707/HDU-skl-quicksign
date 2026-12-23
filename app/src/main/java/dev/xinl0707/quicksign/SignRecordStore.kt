package dev.xinl0707.quicksign

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import androidx.core.database.sqlite.transaction

/**
 * 签到记录本地存储：SQLite（记录）+ 内部文件（网页截图）。
 * 零第三方依赖，仅使用系统 SQLiteOpenHelper。
 *
 * - 库：sign_records.db，单表 records，按提交时间倒序查询
 * - 截图：filesDir/signshots/rec_<id>.jpg（JPEG 质量 82，长边 ≤ 1080px）
 * - 上限：SignRecord.STATUS_MAX 条，超出清理最旧记录并连带删除其截图
 */
class SignRecordStore(context: Context) : SQLiteOpenHelper(context, "sign_records.db", null, 3) {

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS records (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                status INTEGER NOT NULL,
                course_name TEXT DEFAULT '',
                course_start INTEGER DEFAULT 0,
                course_end INTEGER DEFAULT 0,
                code TEXT DEFAULT '',
                method TEXT DEFAULT 'manual',
                ts_submit INTEGER NOT NULL,
                ts_result INTEGER NOT NULL,
                stats_text TEXT DEFAULT '',
                hours_text TEXT DEFAULT '',
                ratio_text TEXT DEFAULT '',
                shot_path TEXT DEFAULT '',
                app_version TEXT DEFAULT '',
                note TEXT DEFAULT '',
                asr_text TEXT DEFAULT '',
                batch_id TEXT NOT NULL DEFAULT ''
            )"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ts_submit ON records(ts_submit DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 → v2：语音签到详情需展示识别依据（MIMO 转写文本）
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE records ADD COLUMN asr_text TEXT DEFAULT ''")
            } catch (e: Exception) {}
        }
        if (oldVersion < 3) db.execSQL("ALTER TABLE records ADD COLUMN batch_id TEXT NOT NULL DEFAULT ''")
    }

    /** 写入一条记录，返回自增 id（截图文件命名依赖） */
    fun insert(rec: SignRecord): Long {
        val cv = ContentValues().apply {
            put("status", rec.status)
            put("course_name", rec.courseName)
            put("course_start", rec.courseStart)
            put("course_end", rec.courseEnd)
            put("code", rec.code)
            put("method", rec.method)
            put("ts_submit", rec.tsSubmit)
            put("ts_result", rec.tsResult)
            put("stats_text", rec.statsText)
            put("hours_text", rec.hoursText)
            put("ratio_text", rec.ratioText)
            put("shot_path", rec.shotPath)
            put("app_version", rec.appVersion)
            put("note", rec.note)
            put("asr_text", rec.asrText)
            put("batch_id", rec.batchId)
        }
        val expired = mutableListOf<Long>()
        val id = writableDatabase.transaction {
            val inserted = insertOrThrow("records", null, cv)
            rawQuery(
                "SELECT id FROM records ORDER BY ts_submit DESC, id DESC LIMIT -1 OFFSET ?",
                arrayOf(SignRecord.STATUS_MAX.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) expired.add(cursor.getLong(0))
            }
            expired.forEach { delete("records", "id=?", arrayOf(it.toString())) }
            inserted
        }
        expired.forEach(::removeLegacyImage)
        return id
    }

    // A late result may resolve only the original unconfirmed row. Never recreate deleted records.
    internal fun resolveUnknown(id: Long, rec: SignRecord) {
        val values = ContentValues().apply {
            put("status", rec.status)
            put("ts_result", rec.tsResult)
            put("course_name", rec.courseName)
            put("hours_text", rec.hoursText)
            put("ratio_text", rec.ratioText)
            put("stats_text", rec.statsText)
        }
        writableDatabase.update("records", values, "id=? AND status=?",
            arrayOf(id.toString(), SignRecord.STATUS_INVALID.toString()))
    }

    internal fun summaries(): List<RecordSummary> {
        val columns = arrayOf(
            "id", "status", "course_name", "course_start", "course_end",
            "code", "method", "ts_result", "stats_text",
            "CASE WHEN note LIKE '多账号 · %' THEN note ELSE '' END AS account", "ts_submit", "batch_id"
        )
        return readableDatabase.query(
            "records", columns, null, null, null, null,
            "ts_submit DESC, id DESC", SignRecord.STATUS_MAX.toString()
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(RecordSummary(
                        id = c.getLong(0), status = c.getInt(1), courseName = c.getString(2),
                        courseStart = c.getLong(3), courseEnd = c.getLong(4),
                        code = c.getString(5), method = c.getString(6),
                        tsResult = c.getLong(7), statsText = c.getString(8), account = c.getString(9),
                        tsSubmit = c.getLong(10), batchId = c.getString(11)
                    ))
                }
            }
        }
    }

    fun get(id: Long): SignRecord? {
        val db = readableDatabase
        db.query("records", null, "id=?", arrayOf(id.toString()), null, null, null, "1")
            .use { c ->
                return if (c.moveToFirst()) recordFrom(c) else null
            }
    }

    fun deleteRecord(id: Long): Boolean {
        val deleted = writableDatabase.delete("records", "id=?", arrayOf(id.toString())) > 0
        if (deleted) removeLegacyImage(id)
        return deleted
    }

    private fun removeLegacyImage(id: Long) {
        // Only delete legacy images generated by this app, never paths supplied by a database row.
        val file = File(appContext.filesDir, "signshots/rec_$id.jpg")
        if (file.exists() && !file.delete()) DebugLog.warn("记录", "旧截图未能清理")
    }

    private fun recordFrom(c: android.database.Cursor): SignRecord = SignRecord(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        status = c.getInt(c.getColumnIndexOrThrow("status")),
        courseName = c.getString(c.getColumnIndexOrThrow("course_name")),
        courseStart = c.getLong(c.getColumnIndexOrThrow("course_start")),
        courseEnd = c.getLong(c.getColumnIndexOrThrow("course_end")),
        code = c.getString(c.getColumnIndexOrThrow("code")),
        method = c.getString(c.getColumnIndexOrThrow("method")),
        tsSubmit = c.getLong(c.getColumnIndexOrThrow("ts_submit")),
        tsResult = c.getLong(c.getColumnIndexOrThrow("ts_result")),
        statsText = c.getString(c.getColumnIndexOrThrow("stats_text")),
        hoursText = c.getString(c.getColumnIndexOrThrow("hours_text")),
        ratioText = c.getString(c.getColumnIndexOrThrow("ratio_text")),
        shotPath = c.getString(c.getColumnIndexOrThrow("shot_path")),
        appVersion = c.getString(c.getColumnIndexOrThrow("app_version")),
        batchId = c.getString(c.getColumnIndexOrThrow("batch_id")),
        note = c.getString(c.getColumnIndexOrThrow("note")),
        asrText = try { c.getString(c.getColumnIndexOrThrow("asr_text")) } catch (e: Exception) { "" }
    )
}

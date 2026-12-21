package dev.xinl0707.quicksign

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 小米 MIMO 云端语音识别引擎（OpenAI 兼容接口，零第三方依赖）——持续切片版。
 *
 * 架构：纯 ASR 转写层（mimo-v2.5-asr）。每 3 秒切最近 10 秒（重叠 7 秒，降低断句概率），
 * 所有切片一律上传（含静音），转写文本流式回传（onResult）。签到码提取由 App 端
 * 本地四步算法完成（去噪声→数字替换→分段→取最长段），不调用大模型。
 *
 * 设计（应对课堂 15 秒签到窗口）：
 * - 录音线程持续写入 10 秒环形缓冲区（PCM 16k 单声道 16bit），全程不中断；
 * - 切片线程每 3 秒截取最近 10 秒 → 所有切片一律上传（含静音，避免轻声漏识别）；
 * - 上传走 2 线程池并行，上传期间录音照常继续，切片不因网络而停顿；
 * - 停止后回调一律作废（stopped 检查），杜绝残留识别结果混入新一轮监听。
 */
class MiMoSpeechEngine(
    private val apiKey: String,
    private val baseUrl: String = "https://api.xiaomimimo.com/v1",
    private val asrModel: String = "mimo-v2.5-asr"
) {
    interface Callback {
        fun onState(text: String)
        /** 每个切片识别出的文本（可能为空串，表示该段无有效语音内容） */
        fun onResult(text: String)
        fun onError(message: String)
        /** 实时录音振幅（0~1，约 25Hz）：由录音线程按 20ms PCM 块计算 RMS 归一化后回传，
         *  供界面声波条按真实麦克风输入波动（不再用规律假波动） */
        fun onAmplitude(level: Float) {}
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val BYTES_PER_SEC = SAMPLE_RATE * 2
        private const val RING_SECONDS = 10
        private const val SLICE_MS = 3000L    // 每 3 秒切一片
        private const val FIRST_SLICE_MS = 6000L  // 首个切片等 6 秒（多攒音频，提高首片捕获率）
        private const val WINDOW_MS = 10000   // 每片取最近 10 秒（重叠 7 秒，降低断句概率）
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ring = ByteArray(RING_SECONDS * BYTES_PER_SEC)
    private var writePos = 0
    private var writtenTotal = 0L
    private val lock = Object()

    @Volatile
    private var stopped = false
    private var recThread: Thread? = null
    private var sliceThread: Thread? = null
    private val active = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    // Keep only the freshest waiting slice during slow connections.
    private val uploadPool = ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy())
    private var delivered = 0

    fun start(cb: Callback) {
        if (recThread?.isAlive == true) return
        stopped = false
        // 重置环形缓冲水位：杜绝上一轮监听的残留音频混入新一轮切片（语音切片残留问题）
        synchronized(lock) {
            writePos = 0
            writtenTotal = 0
        }
        startRecThread(cb)
        startSliceThread(cb)
    }

    /** 手动停止（识别到码 / 用户点停止 / 页面切换时） */
    fun stop() {
        stopped = true
        try { recThread?.interrupt() } catch (e: Exception) {}
        try { sliceThread?.interrupt() } catch (e: Exception) {}
        uploadPool.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        active.forEach { connection -> runCatching { connection.disconnect() } }
    }

    // ------------------------------------------------------------------ 录音线程

    private fun startRecThread(cb: Callback) {
        recThread = Thread {
            var rec: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    if (minBuf > 0) minBuf * 2 else 6400
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    cbSafe(cb) { it.onError("麦克风初始化失败") }
                    return@Thread
                }
                rec.startRecording()
                cbSafe(cb) { it.onState("持续监听中…") }
                val shortBuf = ShortArray(320) // 20ms @16k
                var ampTick = 0
                while (!stopped) {
                    val n = rec.read(shortBuf, 0, shortBuf.size)
                    if (n < 0) {
                        cbSafe(cb) { it.onError("麦克风读取失败") }
                        break
                    }
                    if (n == 0) continue
                    // 实时振幅：本块 RMS 归一化（0~1），每 2 块（约 40ms/25Hz）回传一次主线程
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = shortBuf[i].toDouble()
                        sum += v * v
                    }
                    val rms = if (n > 0) sqrt(sum / n) / 32768.0 else 0.0
                    ampTick++
                    if (ampTick % 2 == 0) {
                        val level = (rms * 8.0).coerceAtMost(1.0).toFloat()   // 增益 8 倍，低音量也可见
                        cbSafe(cb) { it.onAmplitude(level) }
                    }
                    synchronized(lock) {
                        for (i in 0 until n) {
                            val v = shortBuf[i].toInt()
                            ring[writePos] = (v and 0xFF).toByte()
                            ring[(writePos + 1) % ring.size] = ((v shr 8) and 0xFF).toByte()
                            writePos = (writePos + 2) % ring.size
                            writtenTotal++
                        }
                    }
                }
            } catch (e: SecurityException) {
                if (!stopped) cbSafe(cb) { it.onError("麦克风权限已关闭，请在系统设置中开启") }
            } catch (e: Exception) {
                if (!stopped) cbSafe(cb) { it.onError("录音中断，请检查麦克风是否被占用") }
            } finally {
                try { rec?.stop() } catch (e: Exception) {}
                try { rec?.release() } catch (e: Exception) {}
            }
        }.apply { start() }
    }

    // ------------------------------------------------------------------ 切片线程

    private fun startSliceThread(cb: Callback) {
        sliceThread = Thread {
            var sliceNo = 0
            var firstSlice = true
            while (!stopped) {
                // 首个切片等 6 秒再上传（多攒 6 秒音频，提高首片识别捕获率）；
                // 之后每 3 秒往前切一次，每片取最近 10 秒（重叠 7 秒）
                try { Thread.sleep(if (firstSlice) FIRST_SLICE_MS else SLICE_MS) } catch (e: InterruptedException) { break }
                if (stopped) break
                sliceNo++
                firstSlice = false
                val data = readWindow(WINDOW_MS) ?: continue
                if (data.size < BYTES_PER_SEC / 2) continue        // 少于 0.5 秒不上传
                // 所有切片一律上传（含静音），不做 VAD 跳过——避免轻声/安静环境下漏识别
                upload(data, cb, sliceNo)
            }
        }.apply { start() }
    }

    /** 读最近 windowMs 毫秒的 PCM（环形绕回安全）；有效数据不足时返回 null */
    private fun readWindow(ms: Int): ByteArray? {
        synchronized(lock) {
            // writtenTotal 是采样点计数（每 sample +1），转字节数需 ×2；
            // 修复前把采样点数当字节数与 ring.size（字节数）min，导致每片最多只读 5 秒而非 10 秒
            val have = min(writtenTotal * 2L, ring.size.toLong()).toInt()
            if (have < BYTES_PER_SEC / 2) return null
            val readLen = min(ms * BYTES_PER_SEC / 1000, have)
            val start = (writePos - readLen + ring.size) % ring.size
            val out = ByteArray(readLen)
            if (start + readLen <= ring.size) {
                System.arraycopy(ring, start, out, 0, readLen)
            } else {
                val p1 = ring.size - start
                System.arraycopy(ring, start, out, 0, p1)
                System.arraycopy(ring, 0, out, p1, readLen - p1)
            }
            return out
        }
    }

    private fun upload(pcm: ByteArray, cb: Callback, sliceNo: Int) {
        uploadPool.execute {
            if (stopped) return@execute
            try {
                val wav = pcmToWav(pcm, SAMPLE_RATE)
                val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
                val text = recognize(b64, cb) ?: return@execute
                cbSafe(cb) {
                    if (sliceNo > delivered) {
                        delivered = sliceNo
                        it.onResult(text)
                    }
                }
            } catch (e: Exception) {
                if (!stopped) cbSafe(cb) { it.onError("语音服务连接失败，下一段将自动重试") }
            }
        }
    }

    private fun recognize(b64: String, cb: Callback): String? {
        val payload = JSONObject().apply {
            put("model", asrModel)
            // ASR 专用模型（mimo-v2.5-asr）：纯转写，只输出听到的文本
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "input_audio")
                            put("input_audio", JSONObject().apply {
                                put("data", "data:audio/wav;base64,$b64")
                            })
                        })
                    })
                })
            })
            put("asr_options", JSONObject().apply { put("language", "zh") })
        }

        val endpoint = runCatching { URL("${baseUrl.trimEnd('/')}/chat/completions") }.getOrNull()
        if (endpoint == null || endpoint.protocol != "https" || endpoint.host.isBlank() || endpoint.userInfo != null) {
            cbSafe(cb) { it.onError("请检查语音服务 HTTPS 地址") }
            return null
        }
        val conn = endpoint.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.doOutput = true
        active.add(conn)
        try {
            if (stopped) return null
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val message = when (code) {
                    401, 403 -> "API Key 无效或没有访问权限"
                    400, 404 -> "请检查语音模型及接口地址"
                    429 -> "请求频繁，下一段将自动重试"
                    else -> "语音服务暂不可用（$code）"
                }
                cbSafe(cb) { it.onError(message) }
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = try { JSONObject(body) } catch (e: Exception) { null }
            return json
                ?.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                ?.takeIf { it.isNotBlank() }
        } finally {
            active.remove(conn)
            conn.disconnect()
        }
    }

    /** 回调安全投递：投递前/执行时都校验 stopped，杜绝旧监听已排队的结果在停止后仍回调（语音切片残留） */
    private fun cbSafe(cb: Callback, block: (Callback) -> Unit) {
        mainHandler.post {
            if (stopped) return@post
            block(cb)
        }
    }

    /** PCM 16k 单声道 16bit → WAV 文件字节 */
    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size
        val wav = ByteArray(44 + dataSize)
        fun putStr(off: Int, s: String) {
            for (i in s.indices) wav[off + i] = s[i].code.toByte()
        }
        fun putIntLE(off: Int, v: Int) {
            wav[off] = (v and 0xFF).toByte()
            wav[off + 1] = ((v shr 8) and 0xFF).toByte()
            wav[off + 2] = ((v shr 16) and 0xFF).toByte()
            wav[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        fun putShortLE(off: Int, v: Int) {
            wav[off] = (v and 0xFF).toByte()
            wav[off + 1] = ((v shr 8) and 0xFF).toByte()
        }
        putStr(0, "RIFF")
        putIntLE(4, 36 + dataSize)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putIntLE(16, 16)
        putShortLE(20, 1)          // PCM
        putShortLE(22, 1)          // 单声道
        putIntLE(24, sampleRate)
        putIntLE(28, sampleRate * 2)
        putShortLE(32, 2)
        putShortLE(34, 16)
        putStr(36, "data")
        putIntLE(40, dataSize)
        System.arraycopy(pcm, 0, wav, 44, dataSize)
        return wav
    }
}

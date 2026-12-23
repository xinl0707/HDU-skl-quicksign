package dev.xinl0707.quicksign

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 账号密码加密存储。
 * 使用 Android Keystore 生成 AES-256 密钥，AES/GCM 加密后再写入 SharedPreferences，
 * 密钥不出安全芯片，即使设备被 root 也无法直接读出明文密码。
 */
class CredentialStore(context: Context, private val accountId: String = "") {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("quicksign_creds" + accountId, Context.MODE_PRIVATE)

    private val keyAlias = "quicksign_master_key"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(data: String): String? {
        return try {
            val parts = data.split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun displayName(): String = prefs.getString("displayName", null)?.let { decrypt(it) }.orEmpty()
    fun save(username: String, password: String) = save(username, password, null)

    fun save(username: String, password: String, name: String?) {
        val previous = this.username()
        val edit = prefs.edit()
        if (name != null) edit.putString("displayName", encrypt(name.trim()))
        else if (previous != username) edit.remove("displayName")
        if (previous != username) {
            edit.remove("verifiedSession").putLong("sessionEpoch", sessionEpoch() + 1)
            if (accountId.isEmpty()) {
                // Even a manual web login without saved credentials may have an existing session.
                edit.putBoolean("resetSession", true)
            } else {
                edit.putString("webProfile", newProfile())
            }
        }
        edit.putLong("credentialRevision", credentialRevision() + 1)
            .putString("username", encrypt(username))
            .putString("password", encrypt(password))
            .apply()
    }

    fun credentialRevision() = prefs.getLong("credentialRevision", 0L)
    fun needsSessionReset() = prefs.getBoolean("resetSession", false)
    fun setSessionReset(required: Boolean) {
        val edit = prefs.edit().putBoolean("resetSession", required)
        if (required) edit.remove("verifiedSession").putLong("sessionEpoch", sessionEpoch() + 1)
        edit.apply()
    }

    // Only used for a previously verified student in this account's private preferences.
    // Version the encrypted payload so an old async write cannot revive a reset profile.
    internal fun verifiedSession(user: String): String? {
        if (needsSessionReset() || !user.matches(Regex("[0-9]{8}"))) return null
        val sealed = prefs.getString("verifiedSession", null) ?: return null
        val data = decrypt(sealed) ?: return null
        val prefix = "$accountId|$user|${sessionEpoch()}|"
        return if (data.startsWith(prefix)) data.substring(prefix.length).takeIf { it.isNotEmpty() } else null
    }

    internal fun sessionEpoch() = prefs.getLong("sessionEpoch", 0L)

    internal fun rememberSession(user: String, epoch: Long, value: String) {
        if (value.length !in 1..8192 || !user.matches(Regex("[0-9]{8}")) || needsSessionReset() ||
            epoch != sessionEpoch() || username() != user || verifiedSession(user) == value) return
        val sealed = encrypt("$accountId|$user|$epoch|$value")
        if (epoch == sessionEpoch()) prefs.edit().putString("verifiedSession", sealed).apply()
    }

    internal fun forgetSession() {
        prefs.edit().remove("verifiedSession").putLong("sessionEpoch", sessionEpoch() + 1).apply()
    }

    fun username(): String? = prefs.getString("username", null)?.let { decrypt(it) }
    fun password(): String? = prefs.getString("password", null)?.let { decrypt(it) }
    fun hasCredentials(): Boolean = !username().isNullOrEmpty() && !password().isNullOrEmpty()
    fun hideSchedule() = prefs.getBoolean("hideSchedule", false)
    fun setHideSchedule(value: Boolean) = prefs.edit().putBoolean("hideSchedule", value).apply()
    fun autoLogin(): Boolean = prefs.getBoolean("autoLogin", true)
    fun setAutoLogin(enabled: Boolean) = prefs.edit().putBoolean("autoLogin", enabled).apply()

    private fun newProfile() = "qs_account_" + java.util.UUID.randomUUID()

    // No student number, password or session token is used as a browser profile name.
    internal fun browserProfile(): String? {
        if (accountId.isEmpty()) return null
        return prefs.getString("webProfile", null) ?: newProfile().also {
            prefs.edit().putString("webProfile", it).apply()
        }
    }

    internal fun forgetBrowserProfile() {
        check(accountId.isNotEmpty())
        forgetSession()
        prefs.edit().putString("webProfile", newProfile()).apply()
    }

    fun clear() {
        forgetSession()
        prefs.edit().remove("username").remove("password").remove("webProfile").remove("displayName").apply()
    }

    // ------------------------------------------------------------------ 语音引擎配置

    /** MIMO API Key（加密存储） */
    fun mimoApiKey(): String? = prefs.getString("mimo_key", null)?.let { decrypt(it) }

    internal fun configureMiMo(key: String, listen: Boolean) {
        require(key.isNotBlank())
        prefs.edit()
            .putString("mimo_key", encrypt(key.trim()))
            .putString("mimo_url", "https://api.xiaomimimo.com/v1")
            .putString("mimo_asr_model", "mimo-v2.5-asr")
            .putBoolean("auto_listen", listen)
            .apply()
    }

    fun setMimoApiKey(key: String) {
        prefs.edit().putString("mimo_key", if (key.isBlank()) null else encrypt(key)).apply()
    }

    /** MIMO 接口地址（OpenAI 兼容，默认官方地址） */
    fun mimoBaseUrl(): String =
        prefs.getString("mimo_url", "https://api.xiaomimimo.com/v1") ?: "https://api.xiaomimimo.com/v1"

    fun setMimoBaseUrl(url: String) {
        prefs.edit().putString("mimo_url", url.trim()).apply()
    }

    /** MIMO ASR 转写模型（纯语音转写，官方：mimo-v2.5-asr） */
    fun mimoAsrModel(): String =
        prefs.getString("mimo_asr_model", "mimo-v2.5-asr") ?: "mimo-v2.5-asr"

    fun setMimoAsrModel(model: String) {
        prefs.edit().putString("mimo_asr_model", model.trim().ifEmpty { "mimo-v2.5-asr" }).apply()
    }

    /** 自动语音监听：默认开启（进入签到页自动开始持续录音 + 切片识别，仅 MIMO 引擎） */
    fun autoListen(): Boolean = prefs.getBoolean("auto_listen", true)

    fun setAutoListen(enabled: Boolean) {
        prefs.edit().putBoolean("auto_listen", enabled).apply()
    }

    /** 调试日志开关（跨界面共享） */
    fun debugEnabled(): Boolean = prefs.getBoolean("debug", false)

    fun setDebugEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("debug", enabled).apply()
    }

    /** 主页识别信息窗口：默认隐藏（用户要求；开启后在签到面板显示语音识别日志区） */
    fun showSpeechInfo(): Boolean = prefs.getBoolean("show_speech_info", false)

    fun setShowSpeechInfo(enabled: Boolean) {
        prefs.edit().putBoolean("show_speech_info", enabled).apply()
    }

    // ------------------------------------------------------------------ 课表（导入 ICS 文件，固定保存离线使用）

    /** 课表原始 ICS 文本缓存（设置页导入后固定保存，离线使用） */
    fun scheduleCacheIcs(): String? = prefs.getString("schedule_cache", null)

    fun setScheduleCacheIcs(ics: String) {
        prefs.edit().putString("schedule_cache", ics).apply()
    }

    // ------------------------------------------------------------------ 首次引导（免责声明）

    /** 是否已同意免责声明（首次启动引导，同意一次后不再弹出） */
    fun disclaimerAccepted(): Boolean = prefs.getBoolean("disclaimer_accepted", false)

    /** 记录同意信息（时间/版本/设备）到本地 */
    fun setDisclaimerAccepted(record: String) {
        prefs.edit().putBoolean("disclaimer_accepted", true)
            .putString("disclaimer_record", record)
            .putBoolean("auto_listen", prefs.getBoolean("auto_listen", false))
            .putString("guide_step", GuideStep.START.name).apply()
    }

    // Existing installs have consent but no pending step.
    internal fun pendingGuide() = GuideStep.restore(prefs.getString("guide_step", null))

    internal fun setGuide(step: GuideStep?) {
        prefs.edit().putString("guide_step", step?.name).apply()
    }

    /** 读取免责声明同意记录（含时间/版本/设备信息） */
    fun disclaimerRecord(): String = prefs.getString("disclaimer_record", "") ?: ""

    // ------------------------------------------------------------------ 首页底部状态显示（默认显示）

    /** 隐藏首页底部状态栏：默认关（false=显示，true=隐藏） */
    fun hideStatusBar(): Boolean = prefs.getBoolean("hide_status_bar", false)

    fun setHideStatusBar(hide: Boolean) {
        prefs.edit().putBoolean("hide_status_bar", hide).apply()
    }
}

package com.msb.browser.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class LicenseResult(
    val valid: Boolean,
    val message: String,
    val expiredAt: Long = 0L,
    val remainingMs: Long = 0L,
    val remainingText: String = "",
    val forceUpdate: Boolean = false,
    val updateUrl: String = "",
    val licenseKey: String = ""
)

data class LicensePlan(
    val label: String,
    val hours: Int,
    val price: String,
    val originalPrice: String = "",
    val discountBadge: String = ""
)

data class DailyRewardItem(
    val day: Int,
    val minutes: Int
)

data class DailyStatusResponse(
    val enabled: Boolean = true,
    val totalDays: Int = 7,
    val claimedToday: Boolean = false,
    val completedDays: Int = 0,
    val nextDay: Int = 1,
    val todayMinutes: Int = 5,
    val rewards: List<DailyRewardItem> = emptyList()
)

data class PlansResponse(
    val telegram: String,
    val plans: List<LicensePlan>,
    val trialMinutes: Int = 15,
    val minVersionCode: Long = 1L,
    val updateUrl: String = "https://cappibara-browser.pages.dev/CappibaraBrowser.apk",
    val updateMessage: String = ""
)

object LicenseManager {
    const val LICENSE_HOST = "cappibara-license-server.coulosialb.workers.dev"
    const val LICENSE_SERVER_URL = "https://$LICENSE_HOST"
    const val LIVE_PLANS_URL = "https://ai.coulosial.xyz/api/public/cappibara/plans"
    const val DAILY_STATUS_URL = "https://ai.coulosial.xyz/api/public/cappibara/daily/status"
    const val DAILY_CLAIM_URL = "https://ai.coulosial.xyz/api/public/cappibara/daily/claim"

    private const val PREF_NAME = "cappibara_license"
    private const val KEY_LICENSE = "license_key"

    fun isLicensingEnabled(): Boolean = LICENSE_SERVER_URL.isNotBlank()

    fun getSavedKey(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LICENSE, "") ?: ""
    }

    fun saveKey(context: Context, key: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LICENSE, key.trim().uppercase())
            .apply()
    }

    @SuppressLint("HardwareIds")
    fun getDeviceId(context: Context): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
    }

    @Suppress("DEPRECATION")
    fun getApkSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
            digest.joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun resolveViaDoH(host: String): String? {
        val dohEndpoints = listOf(
            "https://1.1.1.1/dns-query?name=$host&type=A",
            "https://dns.google/resolve?name=$host&type=A"
        )
        for (urlStr in dohEndpoints) {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("Accept", "application/dns-json")
                }
                val text = conn.inputStream.bufferedReader().readText()
                val answers = JSONObject(text).optJSONArray("Answer") ?: continue
                for (i in 0 until answers.length()) {
                    val item = answers.getJSONObject(i)
                    if (item.optInt("type") == 1) {
                        val ip = item.optString("data")
                        if (ip.isNotBlank()) return ip
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun requestViaDoHSocket(ip: String, host: String, method: String, path: String, jsonBody: String? = null): Pair<Int, String> {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket = factory.createSocket(InetAddress.getByName(ip), 443) as SSLSocket
        socket.soTimeout = 8000
        val params = socket.sslParameters
        params.serverNames = listOf(SNIHostName(host))
        params.endpointIdentificationAlgorithm = "HTTPS"
        socket.sslParameters = params
        socket.startHandshake()

        val bytes = jsonBody?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val req = buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: $host\r\n")
            if (jsonBody != null) {
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        val out = socket.outputStream
        out.write(req.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()

        val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        val statusLine = reader.readLine() ?: ""
        val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 500
        var isChunked = false
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.lowercase().startsWith("transfer-encoding:") && line.lowercase().contains("chunked")) {
                isChunked = true
            }
        }
        val rawBody = reader.readText()
        socket.close()

        val cleanBody = if (isChunked) decodeChunked(rawBody) else rawBody
        return Pair(code, cleanBody)
    }

    private fun decodeChunked(raw: String): String {
        val sb = StringBuilder()
        var idx = 0
        while (idx < raw.length) {
            val nl = raw.indexOf("\r\n", idx)
            if (nl < 0) break
            val sizeHex = raw.substring(idx, nl).trim().substringBefore(";")
            val size = sizeHex.toIntOrNull(16) ?: break
            if (size == 0) break
            val start = nl + 2
            val end = (start + size).coerceAtMost(raw.length)
            sb.append(raw.substring(start, end))
            idx = end + 2
        }
        return sb.toString().ifBlank { raw }
    }

    private fun httpCall(method: String, path: String, jsonBody: String? = null): Pair<Int, String> {
        val dohIp = resolveViaDoH(LICENSE_HOST)
        return if (dohIp != null) {
            requestViaDoHSocket(dohIp, LICENSE_HOST, method, path, jsonBody)
        } else {
            val endpoint = URL("$LICENSE_SERVER_URL$path")
            val conn = (endpoint.openConnection() as HttpsURLConnection).apply {
                requestMethod = method
                connectTimeout = 8000
                readTimeout = 8000
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val c = conn.responseCode
            val s = if (c in 200..299) conn.inputStream else conn.errorStream
            Pair(c, s?.bufferedReader()?.readText() ?: "{}")
        }
    }

    suspend fun fetchPlans(): PlansResponse = withContext(Dispatchers.IO) {
        try {
            var body = ""
            try {
                val conn = (URL(LIVE_PLANS_URL).openConnection() as HttpsURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode in 200..299) {
                    body = conn.inputStream.bufferedReader().readText()
                }
            } catch (_: Exception) {
            }
            if (body.isBlank()) {
                val (_, fallbackBody) = httpCall("GET", "/api/plans", null)
                body = fallbackBody
            }
            val json = JSONObject(body)
            val tg = json.optString("telegram", "")
            val trialMins = json.optInt("trial_minutes", 15)
            val minVer = json.optLong("min_version_code", 1L)
            val updUrl = json.optString("update_url", "https://cappibara-browser.pages.dev/CappibaraBrowser.apk")
            val updMsg = json.optString("update_message", "")
            val arr = json.optJSONArray("plans")
            val list = mutableListOf<LicensePlan>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(
                        LicensePlan(
                            label = o.optString("label", ""),
                            hours = o.optInt("hours", 1),
                            price = o.optString("price", ""),
                            originalPrice = o.optString("original_price", ""),
                            discountBadge = o.optString("discount_badge", "")
                        )
                    )
                }
            }
            PlansResponse(tg, list, trialMins, minVer, updUrl, updMsg)
        } catch (_: Exception) {
            PlansResponse(
                "coulosial",
                listOf(
                    LicensePlan("1 Jam", 1, "Rp 2.700", "Rp 3.000", "-10%"),
                    LicensePlan("12 Jam", 12, "Rp 25.200", "Rp 36.000", "-30%"),
                    LicensePlan("24 Jam", 24, "Rp 43.200", "Rp 72.000", "-40%")
                )
            )
        }
    }

    suspend fun fetchDailyStatus(context: Context): DailyStatusResponse = withContext(Dispatchers.IO) {
        try {
            val devId = getDeviceId(context)
            val conn = (URL("$DAILY_STATUS_URL?device_id=$devId").openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Accept", "application/json")
            }
            val body = if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().readText() else "{}"
            val json = JSONObject(body)
            val arr = json.optJSONArray("rewards")
            val list = mutableListOf<DailyRewardItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(DailyRewardItem(o.optInt("day", i + 1), o.optInt("minutes", 5)))
                }
            }
            DailyStatusResponse(
                enabled = json.optBoolean("enabled", true),
                totalDays = json.optInt("total_days", 7),
                claimedToday = json.optBoolean("claimed_today", false),
                completedDays = json.optInt("completed_days", 0),
                nextDay = json.optInt("next_day", 1),
                todayMinutes = json.optInt("today_minutes", 5),
                rewards = list
            )
        } catch (_: Exception) {
            DailyStatusResponse(false)
        }
    }

    suspend fun claimDailyLogin(context: Context): LicenseResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("device_id", getDeviceId(context))
            }.toString()
            val conn = (URL(DAILY_CLAIM_URL).openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText() ?: "{}"
            val json = JSONObject(body)
            val valid = json.optBoolean("valid", false)
            val msg = json.optString("message", if (valid) "Daily Login berhasil diklaim" else "Gagal klaim Daily Login")
            val remMs = json.optLong("remaining_ms", 0L)
            val remText = json.optString("remaining_text", "")
            val key = json.optString("license_key", "DAILY-H1")
            LicenseResult(valid, msg, System.currentTimeMillis() + remMs, remMs, remText, false, "", key)
        } catch (e: Exception) {
            LicenseResult(false, "Gagal terhubung ke server Daily Login: ${e.message}")
        }
    }

    suspend fun claimTrial(context: Context): LicenseResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("device_id", getDeviceId(context))
            put("apk_sha256", getApkSha256(context))
        }.toString()
        try {
            val (code, body) = httpCall("POST", "/api/trial", payload)
            val json = JSONObject(body)
            val valid = json.optBoolean("valid", false)
            val key = json.optString("license_key", "")
            val msg = json.optString("message", if (valid) "Trial aktif" else "Trial ditolak ($code)")
            val exp = json.optLong("expired_at", 0L)
            val remMs = json.optLong("remaining_ms", 0L)
            val remText = json.optString("remaining_text", "")
            if (valid && key.isNotBlank()) saveKey(context, key)
            LicenseResult(valid, msg, exp, remMs, remText, false, "", key)
        } catch (e: Exception) {
            LicenseResult(false, "Gagal klaim uji coba: ${e.message}")
        }
    }

    suspend fun verify(context: Context, licenseKey: String): LicenseResult = withContext(Dispatchers.IO) {
        if (!isLicensingEnabled()) {
            return@withContext LicenseResult(true, "Mode Pribadi", Long.MAX_VALUE, Long.MAX_VALUE, "Tanpa batas")
        }
        val cleanKey = licenseKey.trim().uppercase()
        if (cleanKey.isBlank()) {
            return@withContext LicenseResult(false, "Masukkan kode lisensi terlebih dahulu.")
        }

        val payload = JSONObject().apply {
            put("license_key", cleanKey)
            put("device_id", getDeviceId(context))
            put("apk_sha256", getApkSha256(context))
            put("version_code", getAppVersionCode(context))
        }.toString()

        try {
            val (code, body) = httpCall("POST", "/api/verify", payload)
            val json = JSONObject(body)
            val forceUpd = json.optBoolean("force_update", false)
            val updUrl = json.optString("update_url", "")
            val valid = !forceUpd && json.optBoolean("valid", false)
            val msg = json.optString("message", if (valid) "Aktif" else "Lisensi ditolak ($code)")
            val exp = json.optLong("expired_at", 0L)
            val remMs = json.optLong("remaining_ms", 0L)
            val remText = json.optString("remaining_text", "")
            if (valid) saveKey(context, cleanKey)
            LicenseResult(valid, msg, exp, remMs, remText, forceUpd, updUrl, cleanKey)
        } catch (e: Exception) {
            LicenseResult(false, "Gagal terhubung ke server lisensi: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    fun getAppVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        } catch (_: Exception) {
            1L
        }
    }
}

package com.midyatcepte.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Uygulama kapalıyken yeni içerikleri kontrol eder (Android'in izin verdiği en sık aralık: ~15 dk).
 * Firebase Realtime Database'in REST arayüzünü kullanır; ek sunucu gerekmez.
 *  - Toplu bildirimler (broadcasts), duyurular, acil kan, kayıp ilanları: herkese
 *  - Yeni mesajlar: giriş yapmış kullanıcıya
 *  - Esnaf başvurusu, şikayet, sponsor talebi: yöneticiye
 */
class PollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        const val DB = "https://midyatcepte-e24d0-default-rtdb.firebaseio.com"
        const val API_KEY = "AIzaSyBi2FaUNylgPaFBGT_80Og0S3uq9XXrtQM"
        private const val WORK = "midyat-yeni-icerik"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<PollWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        private val BLOOD = mapOf(
            "ArPos" to "A Rh+", "ArNeg" to "A Rh-", "BrPos" to "B Rh+", "BrNeg" to "B Rh-",
            "0rPos" to "0 Rh+", "0rNeg" to "0 Rh-", "ABrPos" to "AB Rh+", "ABrNeg" to "AB Rh-"
        )
        private val REPORT = mapOf("spam" to "Spam / Reklam", "hakaret" to "Hakaret / Küfür", "yanlis" to "Yanlış Bilgi", "other" to "Diğer")
    }

    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Uygulama ön plandayken sayfa zaten canlı bildirim gösteriyor
        if (MainActivity.inForeground) {
            prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            return@withContext Result.success()
        }
        if (!Notifier.permitted(applicationContext)) return@withContext Result.success()

        val now = System.currentTimeMillis()
        val last = prefs.getLong("lastCheck", 0L)
        if (last == 0L) {
            prefs.edit().putLong("lastCheck", now).apply()
            return@withContext Result.success()
        }
        val since = last - 60_000L // küçük bir örtüşme; tekrarları Notifier engeller
        val uid = prefs.getString("uid", "").orEmpty()
        val role = prefs.getString("role", "guest").orEmpty().ifEmpty { "guest" }
        val token = if (uid.isNotEmpty()) idToken() else null

        try {
            query("broadcasts", "sentAt", since, null)?.let { o ->
                o.keys().forEach { k ->
                    val b = o.optJSONObject(k) ?: return@forEach
                    val target = b.optString("target")
                    if (target.isNotEmpty() && target != "all" && target != role) return@forEach
                    show(b.optString("title"), b.optString("msg"), "", "bc")
                }
            }
            query("duyurular", "createdAt", since, null)?.let { o ->
                o.keys().forEach { k ->
                    val d = o.optJSONObject(k) ?: return@forEach
                    show("Yeni duyuru", d.optString("title"), "duyuru", "")
                }
            }
            query("blood", "createdAt", since, null)?.let { o ->
                o.keys().forEach { k ->
                    val b = o.optJSONObject(k) ?: return@forEach
                    if (b.optString("authorKey") == uid || b.optBoolean("resolved")) return@forEach
                    val t = b.optString("bloodType")
                    show("Acil kan ihtiyacı: " + (BLOOD[t] ?: t), b.optString("hospital"), "blood", "blood")
                }
            }
            query("lost", "createdAt", since, null)?.let { o ->
                o.keys().forEach { k ->
                    val l = o.optJSONObject(k) ?: return@forEach
                    if (l.optString("status") != "kayip" || l.optString("authorKey") == uid) return@forEach
                    val loc = l.optString("loc")
                    show("Yeni kayıp ilanı", l.optString("title") + if (loc.isNotEmpty()) " · $loc" else "", "lost", "")
                }
            }
            if (token != null) checkMessages(uid, token, since)
            if (token != null && role == "admin") checkAdmin(token, since)
            prefs.edit().putLong("lastCheck", now).apply()
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun show(title: String, body: String, route: String, tag: String) {
        if (title.isBlank()) return
        Notifier.show(applicationContext, title, body, route, tag)
    }

    private fun checkMessages(uid: String, token: String, since: Long) {
        val chats = get("$DB/chats/$uid.json?auth=$token") ?: return
        chats.keys().forEach { other ->
            val c = chats.optJSONObject(other) ?: return@forEach
            val ts = c.optLong("lastTs")
            if (c.optInt("unread") > 0 && c.optString("lastFrom") != uid && ts > since) {
                show(c.optString("name").ifBlank { "Yeni mesaj" }, c.optString("last").take(80), "chat/$other", "msg-$other")
            }
        }
    }

    private fun checkAdmin(token: String, since: Long) {
        query("esnaf", "createdAt", since, token)?.let { o ->
            o.keys().forEach { k ->
                val e = o.optJSONObject(k) ?: return@forEach
                if (e.optString("status") == "pending") show("Yeni esnaf başvurusu", e.optString("ad").ifBlank { "İşletme" } + " onay bekliyor", "admin", "adm-esnaf")
            }
        }
        query("reports", "createdAt", since, token)?.let { o ->
            o.keys().forEach { k ->
                val r = o.optJSONObject(k) ?: return@forEach
                val who = r.optString("reporterName")
                show("Yeni şikayet", (REPORT[r.optString("reason")] ?: r.optString("reason")) + if (who.isNotEmpty()) " · $who" else "", "admin", "adm-reports")
            }
        }
        query("sponsor_requests", "createdAt", since, token)?.let { o ->
            o.keys().forEach { k ->
                val r = o.optJSONObject(k) ?: return@forEach
                show("Yeni sponsorluk başvurusu", r.optString("name"), "admin", "adm-sponsors")
            }
        }
    }

    private fun query(path: String, orderBy: String, since: Long, token: String?): JSONObject? {
        val ob = URLEncoder.encode("\"$orderBy\"", "UTF-8")
        val auth = if (token != null) "&auth=$token" else ""
        return get("$DB/$path.json?orderBy=$ob&startAt=$since$auth")
    }

    private fun get(url: String): JSONObject? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        return try {
            if (c.responseCode != 200) null
            else {
                val txt = c.inputStream.bufferedReader().use { it.readText() }
                if (txt == "null" || txt.isBlank()) null else JSONObject(txt)
            }
        } finally {
            c.disconnect()
        }
    }

    /** Giriş yapmış kullanıcı için geçici erişim anahtarı (Firebase yenileme anahtarıyla). */
    private fun idToken(): String? {
        val cached = prefs.getString("idToken", null)
        if (cached != null && prefs.getLong("idTokenExp", 0L) > System.currentTimeMillis() + 60_000L) return cached
        val refresh = prefs.getString("refreshToken", null) ?: return null
        val c = URL("https://securetoken.googleapis.com/v1/token?key=$API_KEY").openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use {
                it.write(("grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8")).toByteArray())
            }
            if (c.responseCode != 200) return null
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val id = o.optString("id_token")
            val exp = System.currentTimeMillis() + o.optString("expires_in", "3600").toLong() * 1000L
            prefs.edit()
                .putString("idToken", id)
                .putLong("idTokenExp", exp)
                .putString("refreshToken", o.optString("refresh_token", refresh))
                .apply()
            id
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }
}

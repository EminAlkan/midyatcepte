package com.midyatcepte.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Bildirim kanalları, gösterim ve aynı bildirimin iki kez gelmesini önleme. */
object Notifier {
    const val CH_MSG = "mesajlar"
    const val CH_BLOOD = "acil_kan"
    const val CH_LOST = "kayip"
    const val CH_NEWS = "duyurular"
    const val CH_ADMIN = "yonetici"
    const val EXTRA_ROUTE = "route"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        listOf(
            NotificationChannel(CH_MSG, "Mesajlar", NotificationManager.IMPORTANCE_HIGH).apply { description = "Size gelen yeni mesajlar" },
            NotificationChannel(CH_BLOOD, "Acil kan ihtiyacı", NotificationManager.IMPORTANCE_HIGH).apply { description = "Acil kan bağışı ilanları" },
            NotificationChannel(CH_LOST, "Kayıp ilanları", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Yeni kayıp ilanları" },
            NotificationChannel(CH_NEWS, "Duyurular", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Duyurular ve toplu bildirimler" },
            NotificationChannel(CH_ADMIN, "Yönetici", NotificationManager.IMPORTANCE_HIGH).apply { description = "Yeni başvuru ve şikayetler (yalnızca yöneticiler)" }
        ).forEach { nm.createNotificationChannel(it) }
    }

    fun channelFor(route: String, tag: String): String = when {
        route.startsWith("chat") || tag.startsWith("msg") -> CH_MSG
        route == "blood" || tag == "blood" -> CH_BLOOD
        route == "lost" -> CH_LOST
        route == "admin" || tag.startsWith("adm") -> CH_ADMIN
        else -> CH_NEWS
    }

    fun permitted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Bildirim gösterir. Aynı başlık+metin son 2 gün içinde gösterildiyse tekrar göstermez
     * (uygulama açıkken gelen bildirim ile arka plan kontrolünün çakışmasını önler).
     */
    @SuppressLint("MissingPermission")
    fun show(context: Context, title: String, body: String, route: String, tag: String) {
        if (!permitted(context)) return
        if (alreadyShown(context, title, body)) return
        createChannels(context)
        val id = (title + "|" + body).hashCode()
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_ROUTE, route)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val channel = channelFor(route, tag)
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setColor(0xFF0F766E.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (channel == CH_MSG || channel == CH_BLOOD || channel == CH_ADMIN) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (channel == CH_MSG) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(context).notify(id, n)
    }

    private fun alreadyShown(context: Context, title: String, body: String): Boolean {
        val prefs = context.getSharedPreferences("shown", Context.MODE_PRIVATE)
        val key = (title + "|" + body).hashCode().toString()
        val now = System.currentTimeMillis()
        val map = try { JSONObject(prefs.getString("m", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        // 2 günden eski kayıtları temizle
        val keys = map.keys().asSequence().toList()
        keys.forEach { if (now - map.optLong(it) > 2 * 86_400_000L) map.remove(it) }
        val seen = map.has(key)
        map.put(key, now)
        prefs.edit().putString("m", map.toString()).apply()
        return seen
    }
}

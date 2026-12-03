package com.midyatcepte.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/** Sayfadaki JavaScript'in çağırdığı Android işlemleri (android-bridge.js ile birlikte çalışır). */
class Bridge(private val activity: MainActivity) {

    private fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]+"), "_").trim().ifEmpty { "dosya" }.take(120)

    private fun mimeOf(name: String, given: String): String {
        if (given.isNotBlank()) return given
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /** İndirilen dosyaları (CSV, takvim) İndirilenler/MidyatCepte klasörüne kaydeder. */
    @JavascriptInterface
    fun saveFile(name: String, mime: String, base64: String) {
        val fileName = safeName(name)
        val type = mimeOf(fileName, mime)
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = activity.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, type)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MidyatCepte")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Dosya oluşturulamadı")
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                if (!type.startsWith("image/")) {
                    activity.toast("Kaydedildi: İndirilenler/MidyatCepte/$fileName")
                }
            } else {
                // Android 9 ve öncesi: izin istemeden kaydetmek mümkün değil, paylaşım menüsü açılır
                val file = writeShareFile(fileName, bytes)
                startShare(listOf(file), listOf(type), fileName, "")
            }
        } catch (e: Exception) {
            activity.toast("Dosya kaydedilemedi: ${e.message}")
        }
    }

    /** navigator.share: PDF, evrak ve raporları WhatsApp, e-posta vb. ile paylaşır. */
    @JavascriptInterface
    fun share(json: String) {
        try {
            val o = JSONObject(json)
            val title = o.optString("title")
            val text = listOf(o.optString("text"), o.optString("url")).filter { it.isNotBlank() }.joinToString("\n")
            val arr = o.optJSONArray("files")
            val dir = File(activity.cacheDir, "shared").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val files = mutableListOf<File>()
            val types = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val f = arr.getJSONObject(i)
                    val name = safeName(f.optString("name", "dosya"))
                    files += writeShareFile(name, Base64.decode(f.optString("b64"), Base64.DEFAULT))
                    types += mimeOf(name, f.optString("mime"))
                }
            }
            startShare(files, types, title, text)
        } catch (e: Exception) {
            activity.toast("Paylaşılamadı: ${e.message}")
        }
    }

    /** Sayfadaki Notification API: gerçek Android bildirimi. */
    @JavascriptInterface
    fun notify(title: String, body: String, tag: String, route: String) {
        Notifier.show(activity, title, body, route, tag)
    }

    @JavascriptInterface
    fun notificationPermission(): String = activity.notificationPermissionState()

    @JavascriptInterface
    fun requestNotificationPermission() {
        activity.runOnUiThread { activity.requestNotificationPermission() }
    }

    /** Oturum bilgisi: uygulama kapalıyken mesaj ve yönetici bildirimleri için saklanır. */
    @JavascriptInterface
    fun setSession(json: String) {
        try {
            val o = org.json.JSONObject(json)
            val prefs = activity.getSharedPreferences("session", android.content.Context.MODE_PRIVATE)
            val uid = o.optString("uid")
            val e = prefs.edit().putString("uid", uid).putString("role", o.optString("role", "guest"))
            if (uid.isEmpty()) {
                e.remove("refreshToken").remove("idToken").remove("idTokenExp")
            } else if (o.optString("refreshToken").isNotEmpty() && prefs.getString("uidOfToken", "") != uid) {
                e.putString("refreshToken", o.optString("refreshToken")).putString("uidOfToken", uid).remove("idToken")
            } else if (prefs.getString("refreshToken", "").isNullOrEmpty() && o.optString("refreshToken").isNotEmpty()) {
                e.putString("refreshToken", o.optString("refreshToken")).putString("uidOfToken", uid)
            }
            if (uid.isEmpty()) e.remove("uidOfToken")
            e.apply()
        } catch (ex: Exception) { }
    }

    @JavascriptInterface
    fun setBarColors(top: String, bottom: String) {
        activity.runOnUiThread { activity.setBarColors(top, bottom) }
    }

    @JavascriptInterface
    fun openExternal(url: String) {
        activity.runOnUiThread { activity.openExternal(url) }
    }

    @JavascriptInterface
    fun toast(msg: String) = activity.toast(msg)

    private fun writeShareFile(name: String, bytes: ByteArray): File {
        val dir = File(activity.cacheDir, "shared").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun startShare(files: List<File>, types: List<String>, title: String, text: String) {
        val authority = "${activity.packageName}.files"
        val uris: List<Uri> = files.map { FileProvider.getUriForFile(activity, authority, it) }
        val commonType = when {
            types.isEmpty() -> "text/plain"
            types.distinct().size == 1 -> types.first()
            types.all { it.startsWith("image/") } -> "image/*"
            else -> "*/*"
        }
        val intent = when {
            uris.size > 1 -> Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            uris.size == 1 -> Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, uris[0]) }
            else -> Intent(Intent.ACTION_SEND)
        }.apply {
            type = commonType
            if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
            if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
            if (uris.isNotEmpty()) {
                clipData = ClipData.newRawUri("", uris[0]).also { cd -> uris.drop(1).forEach { cd.addItem(ClipData.Item(it)) } }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        activity.runOnUiThread {
            activity.startActivity(Intent.createChooser(intent, title.ifBlank { "Paylaş" }))
        }
    }
}

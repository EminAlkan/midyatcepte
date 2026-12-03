package com.midyatcepte.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import org.json.JSONObject
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.File

class MainActivity : ComponentActivity() {

    companion object {
        const val HOST = "appassets.androidplatform.net"
        const val START_URL = "https://$HOST/assets/index.html"
        @Volatile var inForeground = false
    }

    private lateinit var web: WebView
    private lateinit var topBar: View
    private lateinit var bottomBar: View

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    private var pendingGeo: Pair<String, GeolocationPermissions.Callback>? = null

    private val pickMultipleImages =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            deliverFiles(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
        }
    private val pickOne =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            deliverFiles(uri?.let { arrayOf(it) })
        }
    private val takePicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val u = cameraUri
            deliverFiles(if (ok && u != null) arrayOf(u) else null)
        }
    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result.values.any { it }
            pendingGeo?.let { (origin, cb) -> cb.invoke(origin, granted, false) }
            pendingGeo = null
            if (!granted) toast("Konum izni verilmedi. Mesafeler için Ayarlar'dan izin verebilirsiniz.")
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val state = notificationPermissionState()
            web.evaluateJavascript("window.__androidNotifResult && __androidNotifResult('$state');", null)
            if (granted) PollWorker.schedule(this)
        }

    private var pageLoaded = false
    private var pendingRoute: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.createChannels(this)
        PollWorker.schedule(this)
        pendingRoute = intent?.getStringExtra(Notifier.EXTRA_ROUTE)?.takeIf { it.isNotBlank() }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        // Üst ve alt çubuk alanları; renkleri sayfanın temasına göre güncellenir
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        topBar = View(this).apply { setBackgroundColor(Color.WHITE) }
        web = WebView(this)
        bottomBar = View(this).apply { setBackgroundColor(Color.WHITE) }
        root.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.layoutParams = (topBar.layoutParams as LinearLayout.LayoutParams).apply { height = bars.top }
            bottomBar.layoutParams = (bottomBar.layoutParams as LinearLayout.LayoutParams).apply { height = maxOf(bars.bottom, ime.bottom) }
            root.setPadding(bars.left, 0, bars.right, 0)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)

        setupWebView()
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(START_URL)
        }

        // İlk açılışta bir kez bildirim izni iste (acil kan, mesaj, duyuru bildirimleri için)
        if (savedInstanceState == null && !getSharedPreferences("ui", MODE_PRIVATE).getBoolean("askedNotif", false)) {
            web.postDelayed({ if (notificationPermissionState() == "default") requestNotificationPermission() }, 8000)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Sayfa kendi pencerelerini (detay, ayarlar) tarayıcı geçmişine işliyor: geri tuşu onları kapatır
                if (web.canGoBack()) {
                    web.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain(HOST)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
            allowContentAccess = true
            textZoom = 100
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        web.addJavascriptInterface(Bridge(this), "Android")

        web.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                pageLoaded = true
                openPendingRecord()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == HOST) return false
                // tel:, mailto:, wa.me, Google Haritalar vb. telefonun kendi uygulamasında açılır
                openExternal(url.toString())
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                if (hasLocationPermission()) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeo = origin to callback
                    locationPermission.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val accept = params.acceptTypes.joinToString(",").lowercase()
                val wantsImage = accept.contains("image")
                return try {
                    when {
                        wantsImage && params.isCaptureEnabled -> launchCamera()
                        wantsImage -> {
                            val multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Fotoğraf ekle")
                                .setItems(arrayOf("Kamera ile çek", "Galeriden seç")) { _, which ->
                                    if (which == 0) launchCamera()
                                    else if (multiple) pickMultipleImages.launch("image/*")
                                    else pickOne.launch("image/*")
                                }
                                .setOnCancelListener { deliverFiles(null) }
                                .show()
                        }
                        else -> pickOne.launch("*/*") // Excel ve yedek dosyaları
                    }
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    toast("Dosya seçici açılamadı")
                    false
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_ROUTE)?.takeIf { it.isNotBlank() }?.let {
            pendingRoute = it
            openPendingRecord()
        }
    }

    /** Bildirime dokunulduysa ilgili sayfayı açar (mesaj, kan ilanı, duyuru...). */
    private fun openPendingRecord() {
        val route = pendingRoute ?: return
        if (!pageLoaded) return
        pendingRoute = null
        web.postDelayed({
            web.evaluateJavascript(
                "(function(r){ if (typeof go === 'function') go(r); else location.hash = '#/' + r; })(" + JSONObject.quote(route) + ");", null
            )
        }, 900)
    }

    fun notificationPermissionState(): String {
        if (Notifier.permitted(this)) return "granted"
        if (Build.VERSION.SDK_INT < 33) return "denied"
        val asked = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("askedNotif", false)
        return if (!asked || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) "default" else "denied"
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && notificationPermissionState() == "default") {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("askedNotif", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            if (notificationPermissionState() != "granted") {
                // Kalıcı olarak reddedilmiş: uygulamanın bildirim ayarlarını aç
                try {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                } catch (e: Exception) { }
            }
            web.evaluateJavascript("window.__androidNotifResult && __androidNotifResult('${notificationPermissionState()}');", null)
        }
    }

    private fun parseCssColor(c: String): Int? {
        val m = Regex("rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)").find(c) ?: return null
        val (r, g, b) = m.destructured
        return Color.rgb(r.toInt(), g.toInt(), b.toInt())
    }

    private fun isLight(color: Int): Boolean =
        (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) > 150

    /** Telefonun üst ve alt çubuklarını uygulamanın o anki temasına uydurur. */
    fun setBarColors(top: String, bottom: String) {
        val t = parseCssColor(top) ?: return
        val b = parseCssColor(bottom) ?: t
        topBar.setBackgroundColor(t)
        bottomBar.setBackgroundColor(b)
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        ctrl.isAppearanceLightStatusBars = isLight(t)
        ctrl.isAppearanceLightNavigationBars = isLight(b)
    }

    private fun launchCamera() {
        try {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "foto_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            cameraUri = uri
            takePicture.launch(uri)
        } catch (e: Exception) {
            deliverFiles(null)
            toast("Kamera açılamadı")
        }
    }

    private fun deliverFiles(uris: Array<Uri>?) {
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun openExternal(url: String) {
        try {
            val intent = if (url.startsWith("intent:")) {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("Bu bağlantıyı açacak uygulama bulunamadı")
        } catch (e: Exception) {
            toast("Bağlantı açılamadı")
        }
    }

    fun toast(msg: String) {
        runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
        web.onResume()
    }

    override fun onPause() {
        inForeground = false
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

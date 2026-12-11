package com.grafic.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var netWeb: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sp = getSharedPreferences("grafik", MODE_PRIVATE)
        val oldHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                sp.edit().putString("crash", sw.toString().take(2500)).commit()
            } catch (_: Throwable) { }
            oldHandler?.uncaughtException(t, e)
        }
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#12141c"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                runOnUiThread { recreate() }
                return true
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme == "http" || r.url.scheme == "https") {
                    startActivity(Intent(Intent.ACTION_VIEW, r.url)); return true
                }
                return false
            }
        }
        web.addJavascriptInterface(Bridge(), "Android")

        // скрытый WebView только для чтения открытого API NEPTUN: настоящий браузерный движок
        // проходит их проверку Cloudflare (JS-испытание), а обычный сетевой запрос — нет.
        // Добавлен ПОД основным WebView (тот непрозрачный и полностью его закрывает), а не 1x1 —
        // крошечный WebView на некоторых телефонах рисует чёрный артефакт.
        netWeb = WebView(this)
        netWeb.setBackgroundColor(Color.parseColor("#12141c"))
        netWeb.settings.javaScriptEnabled = true
        netWeb.settings.domStorageEnabled = true

        val root = FrameLayout(this)
        val mp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        root.addView(netWeb, mp)
        root.addView(web, mp)
        setContentView(root)
        goImmersive()
        web.loadUrl("file:///android_asset/index.html")

        sp.getString("crash", null)?.let { text ->
            sp.edit().remove("crash").commit()
            AlertDialog.Builder(this).setTitle("Прошлый сбой").setMessage(text)
                .setPositiveButton("OK", null).show()
        }

        web.postDelayed({
            try {
                val js = getSystemService(JobScheduler::class.java)
                if (js.getPendingJob(1) == null) {
                    js.schedule(
                        JobInfo.Builder(1, ComponentName(this, ScheduleJobService::class.java))
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .setPeriodic(15 * 60 * 1000L)
                            .build()
                    )
                }
            } catch (_: Exception) { }
        }, 3000)
    }

    private fun goImmersive() {
        try { doImmersive() } catch (_: Exception) { }
    }

    private fun doImmersive() {
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.onBack&&window.onBack())?'1':'0'") { r ->
            if (r != "\"1\"") finish()
        }
    }

    private fun reply(id: Int, block: () -> String) {
        Thread {
            val out = JSONObject()
            try { out.put("ok", true); out.put("data", block()) }
            catch (e: Exception) { out.put("ok", false); out.put("error", e.message ?: e.toString()) }
            val js = "onNative($id, ${JSONObject.quote(out.toString())})"
            runOnUiThread { web.evaluateJavascript(js, null) }
        }.start()
    }

    private fun replyResult(id: Int, result: Result<String>) {
        val out = JSONObject()
        result.fold(
            onSuccess = { out.put("ok", true); out.put("data", it) },
            onFailure = { out.put("ok", false); out.put("error", it.message ?: it.toString()) }
        )
        val js = "onNative($id, ${JSONObject.quote(out.toString())})"
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    private var netState = 0 // 0 не начато, 1 загружается, 2 готово
    private val netQueue = ArrayList<() -> Unit>()
    private val netPending = HashMap<Int, (Result<String>) -> Unit>()
    private var netReqId = 0

    /** Открывает домашнюю страницу NEPTUN один раз: настоящий браузерный движок сам проходит
     *  их проверку (Cloudflare) и сохраняет нужные куки, как обычный браузер. */
    private fun ensureNetPage(whenReady: () -> Unit) {
        if (netState == 2) { whenReady(); return }
        netQueue.add(whenReady)
        if (netState == 1) return
        netState = 1
        runOnUiThread {
            netWeb.addJavascriptInterface(NetBridge(), "AndroidNet")
            netWeb.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, u: String) {
                    // проверку (если она была) решает сама страница через JS и сама себя перезагружает;
                    // ждём немного и считаем сеть готовой — дальнейшие fetch() покажут настоящую ошибку,
                    // если что-то всё ещё не так, а не повиснут навсегда.
                    view.postDelayed({
                        if (netState != 2) { netState = 2; val q = ArrayList(netQueue); netQueue.clear(); q.forEach { it() } }
                    }, 1500)
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (!request.isForMainFrame) return
                    if (netState != 2) { netState = 2; val q = ArrayList(netQueue); netQueue.clear(); q.forEach { it() } }
                }
            }
            netWeb.loadUrl("https://neptun.in.ua/")
        }
    }

    inner class NetBridge {
        @JavascriptInterface
        fun ok(reqId: Int, text: String) { netPending.remove(reqId)?.invoke(Result.success(text)) }
        @JavascriptInterface
        fun err(reqId: Int, msg: String) { netPending.remove(reqId)?.invoke(Result.failure(RuntimeException(msg))) }
    }

    /** Запрашивает url через fetch() изнутри уже открытой страницы NEPTUN — так же, как это сделал бы
     *  настоящий браузер, с теми же куками и защитой от повторной проверки. */
    private fun browserFetch(url: String, cb: (Result<String>) -> Unit) {
        ensureNetPage {
            runOnUiThread {
                val id = ++netReqId
                netPending[id] = cb
                netWeb.postDelayed({
                    netPending.remove(id)?.invoke(Result.failure(RuntimeException("Сайт долго не отвечает")))
                }, 12000)
                val js = "fetch(${JSONObject.quote(url)})" +
                    ".then(function(r){if(!r.ok)throw new Error('HTTP '+r.status);return r.text()})" +
                    ".then(function(t){AndroidNet.ok($id,t)})" +
                    ".catch(function(e){AndroidNet.err($id,String(e&&e.message?e.message:e))});"
                netWeb.evaluateJavascript(js, null)
            }
        }
    }

    inner class Bridge {
        /** Запрос к сайту ДТЕК (график, адреса). */
        @JavascriptInterface
        fun request(id: Int, method: String, fieldsJson: String) =
            reply(id) { DtekApi.post(method, fieldsJson) }

        /** Чтение открытого API NEPTUN (только neptun.in.ua), через скрытый браузер. Карты районов/областей кешируются на 7 дней. */
        @JavascriptInterface
        fun get(id: Int, url: String) {
            if (!url.startsWith("https://neptun.in.ua/")) {
                replyResult(id, Result.failure(RuntimeException("Адрес не разрешён"))); return
            }
            if (url.endsWith(".geojson")) {
                val f = File(cacheDir, "geo_" + url.hashCode())
                if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 86400000) {
                    replyResult(id, Result.success(f.readText())); return
                }
            }
            browserFetch(url) { result ->
                result.onSuccess { txt ->
                    if (url.endsWith(".geojson")) {
                        try { File(cacheDir, "geo_" + url.hashCode()).writeText(txt) } catch (_: Exception) { }
                    }
                }
                replyResult(id, result)
            }
        }

        /** Запоминает адрес для фоновой проверки графика. */
        @JavascriptInterface
        fun saveAddress(city: String, street: String, house: String) {
            val sp = getSharedPreferences("grafik", MODE_PRIVATE)
            val same = sp.getString("city", "") == city && sp.getString("street", "") == street &&
                sp.getString("house", "") == house
            sp.edit().putString("city", city).putString("street", street).putString("house", house).apply()
            if (!same) sp.edit().remove("sigToday").remove("sigTomorrow").apply()
            Thread {
                try {
                    val sigs = DtekApi.scheduleSignatures(city, street, house)
                    val e = sp.edit()
                    if (sp.getString("sigToday", null) == null) e.putString("sigToday", sigs.getOrNull(0))
                    if (sp.getString("sigTomorrow", null) == null) e.putString("sigTomorrow", sigs.getOrNull(1))
                    e.apply()
                } catch (_: Exception) { }
            }.start()
        }

        @JavascriptInterface
        fun askNotify() {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) runOnUiThread {
                try { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) } catch (_: Exception) { }
            }
        }
    }
}

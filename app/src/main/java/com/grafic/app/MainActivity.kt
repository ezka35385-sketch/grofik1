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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    private lateinit var web: WebView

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
        setContentView(web)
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

    inner class Bridge {
        /** Запрос к сайту ДТЕК (график, адреса). */
        @JavascriptInterface
        fun request(id: Int, method: String, fieldsJson: String) =
            reply(id) { DtekApi.post(method, fieldsJson) }

        /** Чтение открытого API NEPTUN (только neptun.in.ua). Карты областей кешируются на 7 дней. */
        @JavascriptInterface
        fun get(id: Int, url: String) = reply(id) {
            if (!url.startsWith("https://neptun.in.ua/")) throw RuntimeException("Адрес не разрешён")
            if (url.endsWith(".geojson")) {
                val f = File(cacheDir, "geo_" + url.hashCode())
                if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 86400000) f.readText()
                else DtekApi.httpGet(url).also { f.writeText(it) }
            } else DtekApi.httpGet(url)
        }

        /** Запоминает адрес для фоновой проверки графика. */
        @JavascriptInterface
        fun saveAddress(city: String, street: String, house: String) {
            val sp = getSharedPreferences("grafik", MODE_PRIVATE)
            val same = sp.getString("city", "") == city && sp.getString("street", "") == street &&
                sp.getString("house", "") == house
            sp.edit().putString("city", city).putString("street", street).putString("house", house).apply()
            if (!same || sp.getString("sig", null) == null) Thread {
                try {
                    DtekApi.scheduleSignature(city, street, house)?.let {
                        sp.edit().putString("sig", it).apply()
                    }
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

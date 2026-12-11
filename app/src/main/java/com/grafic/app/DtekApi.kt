package com.grafic.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Сетевой слой: запросы к сайту ДТЕК и чтение открытого API NEPTUN. */
object DtekApi {
    const val BASE = "https://www.dtek-oem.com.ua"
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    @Volatile private var token: String? = null

    init { try { CookieHandler.setDefault(CookieManager()) } catch (_: Exception) { } }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 25000
            readTimeout = 25000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "uk,ru;q=0.8")
        }

    private fun fetchToken(): String {
        val html = open("$BASE/ua/shutdowns").inputStream.bufferedReader().readText()
        return Regex("name=\"csrf-token\"\\s+content=\"([^\"]+)\"").find(html)?.groupValues?.get(1)
            ?: throw RuntimeException("Сайт не отдал токен (возможно, включена защита от ботов).")
    }

    private fun doPost(body: String, t: String): String {
        val c = open("$BASE/ua/ajax")
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("X-CSRF-Token", t)
        c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        c.setRequestProperty("Referer", "$BASE/ua/shutdowns")
        c.setRequestProperty("Origin", BASE)
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return c.inputStream.bufferedReader().readText()
    }

    fun post(method: String, fieldsJson: String): String {
        val arr = JSONArray(fieldsJson)
        val sb = StringBuilder("method=").append(enc(method))
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            sb.append("&data[$i][name]=").append(enc(p.getString(0)))
            sb.append("&data[$i][value]=").append(enc(p.getString(1)))
        }
        for (attempt in 0..1) {
            val t = token ?: fetchToken().also { token = it }
            try {
                val r = doPost(sb.toString(), t)
                if (!r.trimStart().startsWith("<")) return r
            } catch (ex: IOException) {
                if (attempt == 1) throw ex
            }
            token = null
        }
        throw RuntimeException("Сайт вернул не данные, а страницу (возможно, защита от ботов).")
    }

    fun httpGet(url: String): String {
        val c = open(url)
        val code = c.responseCode
        if (code !in 200..299) {
            val err = try { c.errorStream?.bufferedReader()?.readText() } catch (_: Exception) { null }
            throw RuntimeException("HTTP $code" + (if (!err.isNullOrBlank()) ": " + err.take(200) else ""))
        }
        return c.inputStream.bufferedReader().readText()
    }

    private fun hash(s: String): String = MessageDigest.getInstance("SHA-256")
        .digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Отдельный отпечаток графика на сегодня и на завтра: index 0 и 1, null — сайт его ещё не дал. */
    fun scheduleSignatures(city: String, street: String, house: String): List<String?> {
        val now = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(Date())
        val f = JSONArray()
            .put(JSONArray().put("city").put(city))
            .put(JSONArray().put("street").put(street))
            .put(JSONArray().put("updateFact").put(now))
        val d = JSONObject(post("getHomeNum", f.toString()))
        val hs = d.optJSONObject("data")?.optJSONObject(house) ?: return listOf(null, null)
        val g = hs.optJSONArray("sub_type_reason")?.optString(0)
        val fact = d.optJSONObject("fact")?.optJSONObject("data") ?: return listOf(null, null)
        var keys = fact.keys().asSequence().sortedBy { it.toLongOrNull() ?: 0L }.toList()
        val today = d.optJSONObject("fact")?.opt("today")?.toString()
        if (today != null && keys.contains(today)) keys = keys.subList(keys.indexOf(today), keys.size)
        return (0..1).map { n ->
            val k = keys.getOrNull(n) ?: return@map null
            val day = fact.optJSONObject(k) ?: return@map null
            val grp = (if (g != null) day.optJSONObject(g) else day.keys().asSequence().firstOrNull()?.let { day.optJSONObject(it) })
                ?: return@map null
            val sb = StringBuilder()
            for (h in grp.keys().asSequence().sortedBy { it.toIntOrNull() ?: 0 }) {
                sb.append(h).append('=').append(grp.optString(h)).append(';')
            }
            hash(sb.toString())
        }
    }
}

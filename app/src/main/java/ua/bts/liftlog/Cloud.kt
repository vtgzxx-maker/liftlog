package ua.bts.liftlog

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Internet sync through Firebase Realtime Database (REST, no SDK).
 * Each phone signs in anonymously; the data lives under journals/<code>/days/<date>/{e,s}:
 * "e" is written only by the admin (counts), "s" only by the operator (signature).
 */
object Cloud {
    private const val KEY = "AIzaSyDvuBQ5ow1LbEDYh0AUor-uOoy3ZmnfNlc"
    private const val DB = "https://liftlog-oblik-default-rtdb.europe-west1.firebasedatabase.app"

    private var idToken: String? = null
    private var expiresAt = 0L

    class HttpResult(val code: Int, val body: String)

    private fun http(method: String, url: String, body: String? = null,
                     type: String = "application/json; charset=utf-8", override: String? = null): HttpResult {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15000
            c.readTimeout = 20000
            if (override != null) c.setRequestProperty("X-HTTP-Method-Override", override)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code < 400) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpResult(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("log", 0)

    fun code(c: Context): String? = prefs(c).getString("journal", null)

    fun setCode(c: Context, code: String) {
        prefs(c).edit().putString("journal", normalize(code)).apply()
    }

    fun normalize(s: String) = s.uppercase().filter { it.isLetterOrDigit() }

    /** 20 characters without look-alike letters, shown in groups of 4 */
    fun newCode(): String {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..20).map { abc[r.nextInt(abc.length)] }.joinToString("")
    }

    fun pretty(code: String) = code.chunked(4).joinToString("-")

    @Synchronized
    private fun token(c: Context): String {
        val now = System.currentTimeMillis()
        idToken?.let { if (now < expiresAt) return it }
        val rt = prefs(c).getString("rt", null)
        if (rt != null) {
            val r = http("POST", "https://securetoken.googleapis.com/v1/token?key=$KEY",
                "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(rt, "UTF-8"),
                "application/x-www-form-urlencoded")
            if (r.code == 200) {
                val j = JSONObject(r.body)
                idToken = j.getString("id_token")
                expiresAt = now + (j.optString("expires_in", "3600").toLong() - 120) * 1000
                prefs(c).edit().putString("rt", j.getString("refresh_token")).apply()
                return idToken!!
            }
        }
        val r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$KEY",
            "{\"returnSecureToken\":true}")
        if (r.code != 200) throw IllegalStateException("Вхід не вдався (${r.code})")
        val j = JSONObject(r.body)
        idToken = j.getString("idToken")
        expiresAt = now + (j.optString("expiresIn", "3600").toLong() - 120) * 1000
        prefs(c).edit().putString("rt", j.getString("refreshToken")).apply()
        return idToken!!
    }

    private fun base(c: Context): String {
        val code = code(c) ?: throw IllegalStateException("Не вказано код журналу")
        return "$DB/journals/$code/days"
    }

    /** Reads every day stored online. */
    fun fetch(c: Context): Map<String, Day> {
        val t = token(c)
        val r = http("GET", base(c) + ".json?auth=" + URLEncoder.encode(t, "UTF-8"))
        if (r.code != 200) throw IllegalStateException("Помилка читання (${r.code})")
        val m = HashMap<String, Day>()
        if (r.body.isBlank() || r.body == "null") return m
        val o = JSONObject(r.body)
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val d = o.optJSONObject(k) ?: continue
            val day = Day()
            d.optJSONObject("e")?.let { e ->
                day.cash = e.optInt("cash"); day.card = e.optInt("card")
                day.note = e.optString("note"); day.editAt = e.optLong("editAt")
                day.priceCash = e.optInt("priceCash"); day.priceCard = e.optInt("priceCard")
            }
            d.optJSONObject("pa")?.let { a ->
                day.payA = a.optBoolean("paid"); day.payAAmt = a.optInt("amount"); day.payAAt = a.optLong("at")
            }
            d.optJSONObject("po")?.let { a ->
                day.payO = a.optBoolean("paid"); day.payOAmt = a.optInt("amount"); day.payOAt = a.optLong("at")
            }
            d.optJSONObject("s")?.let { s ->
                day.signed = s.optBoolean("signed"); day.sigCash = s.optInt("sigCash")
                day.sigCard = s.optInt("sigCard"); day.sig = s.optString("sig"); day.sigAt = s.optLong("sigAt")
            }
            m[k] = day
        }
        return m
    }

    fun editJson(d: Day): JSONObject = JSONObject()
        .put("cash", d.cash).put("card", d.card).put("note", d.note).put("editAt", d.editAt)
        .put("priceCash", d.priceCash).put("priceCard", d.priceCard)

    fun payAJson(d: Day): JSONObject = JSONObject().put("paid", d.payA).put("amount", d.payAAmt).put("at", d.payAAt)
    fun payOJson(d: Day): JSONObject = JSONObject().put("paid", d.payO).put("amount", d.payOAmt).put("at", d.payOAt)

    fun sigJson(d: Day): JSONObject = JSONObject()
        .put("signed", d.signed).put("sigCash", d.sigCash).put("sigCard", d.sigCard)
        .put("sig", d.sig).put("sigAt", d.sigAt)

    /** Writes several "date/e" or "date/s" parts in one request. */
    fun push(c: Context, patch: JSONObject) {
        if (patch.length() == 0) return
        val t = token(c)
        val r = http("POST", base(c) + ".json?auth=" + URLEncoder.encode(t, "UTF-8"),
            patch.toString(), override = "PATCH")
        if (r.code != 200) throw IllegalStateException("Помилка запису (${r.code})")
    }
}

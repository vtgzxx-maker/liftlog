package ua.bts.liftlog

import android.content.Context
import org.json.JSONObject
import java.util.Calendar

/** One day of the log. Counts are written by the admin phone, the signature by the operator phone. */
class Day(
    var cash: Int = 0, var card: Int = 0, var note: String = "", var editAt: Long = 0,
    var signed: Boolean = false, var sigCash: Int = 0, var sigCard: Int = 0,
    var sig: String = "", var sigAt: Long = 0
) {
    val total get() = cash + card

    /** 0 empty, 1 waiting for signature, 2 signed, 3 changed after signature */
    fun status(): Int = when {
        signed && sigCash == cash && sigCard == card -> 2
        signed -> 3
        total > 0 -> 1
        else -> 0
    }

    fun toJson(): JSONObject = JSONObject()
        .put("cash", cash).put("card", card).put("note", note).put("editAt", editAt)
        .put("signed", signed).put("sigCash", sigCash).put("sigCard", sigCard)
        .put("sig", sig).put("sigAt", sigAt)

    companion object {
        fun from(o: JSONObject) = Day(
            o.optInt("cash"), o.optInt("card"), o.optString("note"), o.optLong("editAt"),
            o.optBoolean("signed"), o.optInt("sigCash"), o.optInt("sigCard"),
            o.optString("sig"), o.optLong("sigAt")
        )
    }
}

object Store {
    val days = HashMap<String, Day>()
    var lastSync: Long = 0

    fun load(c: Context) {
        val p = c.getSharedPreferences("log", 0)
        days.clear()
        days.putAll(parse(JSONObject(p.getString("days", "{}") ?: "{}")))
        lastSync = p.getLong("lastSync", 0)
    }

    fun save(c: Context) {
        c.getSharedPreferences("log", 0).edit()
            .putString("days", toJson().toString())
            .putLong("lastSync", lastSync)
            .apply()
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        for ((k, v) in days) o.put(k, v.toJson())
        return o
    }

    fun parse(o: JSONObject): Map<String, Day> {
        val m = HashMap<String, Day>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            m[k] = Day.from(o.getJSONObject(k))
        }
        return m
    }

    /** Newer counts win, newer signature wins. Each phone writes only its own part, so nothing is lost. */
    fun merge(other: Map<String, Day>): Int {
        var changed = 0
        for ((k, o) in other) {
            val d = days.getOrPut(k) { Day() }
            if (o.editAt > d.editAt) {
                d.cash = o.cash; d.card = o.card; d.note = o.note; d.editAt = o.editAt; changed++
            }
            if (o.sigAt > d.sigAt) {
                d.signed = o.signed; d.sigCash = o.sigCash; d.sigCard = o.sigCard
                d.sig = o.sig; d.sigAt = o.sigAt; changed++
            }
        }
        return changed
    }

    fun get(k: String): Day = days[k] ?: Day()
}

object Cal {
    val MON = arrayOf("Січень", "Лютий", "Березень", "Квітень", "Травень", "Червень",
        "Липень", "Серпень", "Вересень", "Жовтень", "Листопад", "Грудень")
    val DOW = arrayOf("Нд", "Пн", "Вт", "Ср", "Чт", "Пт", "Сб")

    /** (year, month0) from December 2026 to December 2027 */
    val months: List<Pair<Int, Int>> = listOf(2026 to 11) + (0..11).map { 2027 to it }

    fun pad(n: Int) = if (n < 10) "0$n" else "$n"
    fun key(y: Int, m: Int, d: Int) = "$y-${pad(m + 1)}-${pad(d)}"
    fun firstDay(y: Int, m: Int) = if (y == 2026 && m == 11) 9 else 1

    fun daysIn(y: Int, m: Int): Int {
        val c = Calendar.getInstance(); c.clear(); c.set(y, m, 1)
        return c.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    fun weekday(y: Int, m: Int, d: Int): Int {
        val c = Calendar.getInstance(); c.clear(); c.set(y, m, d)
        return c.get(Calendar.DAY_OF_WEEK) - 1
    }

    data class D(val key: String, val y: Int, val m: Int, val d: Int)

    fun dayList(i: Int): List<D> {
        val (y, m) = months[i]
        return (firstDay(y, m)..daysIn(y, m)).map { D(key(y, m, it), y, m, it) }
    }

    fun today(): String {
        val c = Calendar.getInstance()
        return key(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
    }

    fun currentIndex(): Int {
        val c = Calendar.getInstance()
        val i = months.indexOf(c.get(Calendar.YEAR) to c.get(Calendar.MONTH))
        return if (i < 0) 0 else i
    }

    class Tot(var cash: Int = 0, var card: Int = 0, var signed: Int = 0, var filled: Int = 0) {
        val total get() = cash + card
    }

    fun monthTotal(i: Int): Tot {
        val t = Tot()
        for (x in dayList(i)) {
            val d = Store.get(x.key)
            t.cash += d.cash; t.card += d.card
            val s = d.status()
            if (s != 0) t.filled++
            if (s == 2) t.signed++
        }
        return t
    }
}

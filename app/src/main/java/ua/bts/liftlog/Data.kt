package ua.bts.liftlog

import android.content.Context
import org.json.JSONObject
import java.util.Calendar

/** One day of the log. Counts are written by the admin phone, the signature by the operator phone. */
class Day(
    var cash: Int = 0, var card: Int = 0, var note: String = "", var editAt: Long = 0,
    var signed: Boolean = false, var sigCash: Int = 0, var sigCard: Int = 0,
    var sig: String = "", var sigAt: Long = 0,
    var priceCash: Int = 0, var priceCard: Int = 0,
    var payA: Boolean = false, var payAAmt: Int = 0, var payAAt: Long = 0,
    var payO: Boolean = false, var payOAmt: Int = 0, var payOAt: Long = 0
) {
    val total get() = cash + card
    val pc get() = if (priceCash > 0) priceCash else Prices.cash
    val pk get() = if (priceCard > 0) priceCard else Prices.card
    val sumCash get() = cash * pc
    val sumCard get() = card * pk
    val amount get() = sumCash + sumCard

    /** 0 nothing to pay, 1 not confirmed, 2 confirmed by one side, 3 paid (both), 4 amount changed after confirmation */
    fun payStatus(): Int {
        val a = amount
        return when {
            a == 0 && !payA && !payO -> 0
            (payA && payAAmt != a) || (payO && payOAmt != a) -> 4
            payA && payO -> 3
            payA || payO -> 2
            else -> 1
        }
    }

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
        .put("priceCash", priceCash).put("priceCard", priceCard)
        .put("payA", payA).put("payAAmt", payAAmt).put("payAAt", payAAt)
        .put("payO", payO).put("payOAmt", payOAmt).put("payOAt", payOAt)

    companion object {
        fun from(o: JSONObject) = Day(
            o.optInt("cash"), o.optInt("card"), o.optString("note"), o.optLong("editAt"),
            o.optBoolean("signed"), o.optInt("sigCash"), o.optInt("sigCard"),
            o.optString("sig"), o.optLong("sigAt"),
            o.optInt("priceCash"), o.optInt("priceCard"),
            o.optBoolean("payA"), o.optInt("payAAmt"), o.optLong("payAAt"),
            o.optBoolean("payO"), o.optInt("payOAmt"), o.optLong("payOAt")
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
        Prices.load(c)
        // records made before prices existed keep the prices of that time
        for (d in days.values) if (d.editAt > 0 && d.priceCash == 0 && d.priceCard == 0) {
            d.priceCash = Prices.START_CASH; d.priceCard = Prices.START_CARD
        }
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
                d.cash = o.cash; d.card = o.card; d.note = o.note; d.editAt = o.editAt
                if (o.priceCash > 0 || o.priceCard > 0) { d.priceCash = o.priceCash; d.priceCard = o.priceCard }
                changed++
            }
            if (o.payAAt > d.payAAt) { d.payA = o.payA; d.payAAmt = o.payAAmt; d.payAAt = o.payAAt; changed++ }
            if (o.payOAt > d.payOAt) { d.payO = o.payO; d.payOAmt = o.payOAmt; d.payOAt = o.payOAt; changed++ }
            if (o.sigAt > d.sigAt) {
                d.signed = o.signed; d.sigCash = o.sigCash; d.sigCard = o.sigCard
                d.sig = o.sig; d.sigAt = o.sigAt; changed++
            }
        }
        return changed
    }

    fun get(k: String): Day = days[k] ?: Day()
}

/** Default price per lift, changeable by the admin; used for days without their own price. */
object Prices {
    const val START_CASH = 120
    const val START_CARD = 220
    var cash = START_CASH
    var card = START_CARD

    fun load(c: Context) {
        val p = c.getSharedPreferences("log", 0)
        cash = p.getInt("priceCash", START_CASH); card = p.getInt("priceCard", START_CARD)
    }

    fun save(c: Context) {
        c.getSharedPreferences("log", 0).edit().putInt("priceCash", cash).putInt("priceCard", card).apply()
    }
}

fun money(v: Int): String {
    val s = Math.abs(v).toString().reversed().chunked(3).joinToString(" ").reversed()
    return (if (v < 0) "-" else "") + s + " грн"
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

    class Tot(var cash: Int = 0, var card: Int = 0, var signed: Int = 0, var filled: Int = 0,
              var sumCash: Int = 0, var sumCard: Int = 0, var paid: Int = 0, var half: Int = 0) {
        val total get() = cash + card
        val sum get() = sumCash + sumCard
        val unpaid get() = sum - paid
    }

    fun monthTotal(i: Int): Tot {
        val t = Tot()
        for (x in dayList(i)) {
            val d = Store.get(x.key)
            t.cash += d.cash; t.card += d.card
            t.sumCash += d.sumCash; t.sumCard += d.sumCard
            if (d.payStatus() == 3) t.paid += d.amount
            if (d.payStatus() == 2 || d.payStatus() == 4) t.half += d.amount
            val s = d.status()
            if (s != 0) t.filled++
            if (s == 2) t.signed++
        }
        return t
    }
}

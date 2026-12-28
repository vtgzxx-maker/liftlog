package ua.bts.liftlog

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.Editable
import android.text.Html
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    companion object {
        val APP_UUID: UUID = UUID.fromString("6f1c2a4e-3b7d-4c9a-9e51-2a7d5b0c8e11")
        const val ADMIN = "admin"
        const val OPERATOR = "operator"
        const val REQ_BT = 7
        val YELLOW = Color.rgb(245, 184, 0)
        val INK = Color.rgb(20, 20, 20)
        val BG = Color.rgb(241, 239, 232)
        val GREY = Color.rgb(231, 227, 216)
        val MUTED = Color.rgb(102, 98, 90)
        val CASH = Color.rgb(29, 122, 58)
        val CARD = Color.rgb(31, 86, 184)
        val RED = Color.rgb(179, 38, 30)
    }

    private var role: String? = null
    private var cur = 0
    private lateinit var list: LinearLayout
    private lateinit var monthTv: TextView
    private lateinit var roleTv: TextView
    private lateinit var syncTv: TextView
    private lateinit var kCash: TextView
    private lateinit var kCard: TextView
    private lateinit var kTotal: TextView
    private lateinit var kSigned: TextView
    private lateinit var kPay: TextView
    private lateinit var kUnpaid: TextView
    private lateinit var payBar: View
    private lateinit var sCash: TextView
    private lateinit var sCard: TextView
    private lateinit var sTotal: TextView
    private lateinit var prevBtn: Button
    private lateinit var nextBtn: Button
    private var pendingBt: (() -> Unit)? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var waitDialog: AlertDialog? = null
    private val handler = Handler(Looper.getMainLooper())
    private var syncing = false
    private var resumed = false
    private var cloudLine = ""
    private var stepHook: () -> Unit = {}
    private val autoSync = Runnable { cloudSync(true) }
    private val periodic = object : Runnable {
        override fun run() { cloudSync(true); handler.postDelayed(this, 30_000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.load(this)
        role = getSharedPreferences("log", 0).getString("role", null)
        cur = Cal.currentIndex()
        buildUi()
        render()
        if (role == null) askRole() else ensureCode()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        handler.removeCallbacks(periodic)
        handler.post(periodic)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        handler.removeCallbacks(periodic)
        Store.save(this)
    }

    // ---------- internet sync ----------

    private fun saved() {
        Store.save(this); render()
        handler.removeCallbacks(autoSync)
        handler.postDelayed(autoSync, 1500)
    }

    private fun timeNow() = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private fun cloudSync(quiet: Boolean) {
        if (syncing || Cloud.code(this) == null) {
            if (!quiet && Cloud.code(this) == null) ensureCode()
            return
        }
        syncing = true
        if (!quiet) { cloudLine = "Синхронізація…"; render() }
        thread {
            try {
                val remote = Cloud.fetch(this)
                val patch = onMain {
                    Store.merge(remote)
                    val p = JSONObject()
                    for ((k, d) in Store.days) {
                        val r = remote[k]
                        if (d.editAt > (r?.editAt ?: 0L)) p.put("$k/e", Cloud.editJson(d))
                        if (d.sigAt > (r?.sigAt ?: 0L)) p.put("$k/s", Cloud.sigJson(d))
                        if (d.payAAt > (r?.payAAt ?: 0L)) p.put("$k/pa", Cloud.payAJson(d))
                        if (d.payOAt > (r?.payOAt ?: 0L)) p.put("$k/po", Cloud.payOJson(d))
                    }
                    Store.save(this); render()
                    p
                }
                Cloud.push(this, patch)
                onMain {
                    Store.lastSync = System.currentTimeMillis()
                    cloudLine = "✓ Синхронізовано через інтернет о ${timeNow()}"
                    Store.save(this); render()
                    if (!quiet) toast("Синхронізовано ✓")
                }
            } catch (e: Exception) {
                onMain {
                    cloudLine = "Немає зв'язку — дані збережено на телефоні (${timeNow()})"
                    render()
                    if (!quiet) toast("Не вдалося синхронізувати: ${e.message ?: "немає інтернету"}")
                }
            } finally {
                syncing = false
            }
        }
    }

    private fun ensureCode() {
        if (Cloud.code(this) != null) return
        if (role == ADMIN) {
            Cloud.setCode(this, Cloud.newCode())
            showCode(true)
            cloudSync(true)
        } else if (role == OPERATOR) askCode()
    }

    private fun showCode(first: Boolean) {
        val code = Cloud.code(this)
        if (code == null) { ensureCode(); return }
        val msg = (if (first) "Для вашого журналу створено код. Надішліть його погрузчику — він введе його у своїй програмі.\n\n" else "") +
            "Код журналу:\n\n${Cloud.pretty(code)}"
        val b = AlertDialog.Builder(this).setTitle("Код журналу").setMessage(msg)
            .setPositiveButton("Надіслати") { _, _ ->
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Код журналу «Облік підйомів»: ${Cloud.pretty(code)}")
                }
                startActivity(Intent.createChooser(i, "Надіслати код"))
            }
            .setNegativeButton("Закрити", null)
        if (!first) b.setNeutralButton("Ввести інший") { _, _ -> askCode() }
        b.show()
    }

    private fun askCode() {
        val input = EditText(this).apply {
            hint = "XXXX-XXXX-XXXX-XXXX-XXXX"; textSize = 18f
            setText(Cloud.code(this@MainActivity)?.let { Cloud.pretty(it) } ?: "")
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input, lp(-1, -2)) }
        AlertDialog.Builder(this).setTitle("Введіть код журналу")
            .setMessage("Код дає адміністратор (його видно в адміністратора: «Ще» → «Код журналу»).")
            .setView(box)
            .setPositiveButton("Зберегти") { _, _ ->
                val c = Cloud.normalize(input.text.toString())
                if (c.length < 16) { toast("Код закороткий — перевірте його"); askCode() }
                else { Cloud.setCode(this, c); cloudSync(false) }
            }
            .setNegativeButton("Пізніше", null)
            .show()
    }

    private fun moreMenu() {
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add("Підтвердити оплату за весь місяць" to { payMonth() })
        if (role == ADMIN) actions.add("Ціни за підйом" to { editPrices() })
        actions.add("Надіслати звіт за місяць" to { shareMonth() })
        actions.add("Код журналу" to { showCode(false) })
        actions.add("Синхронізація по Bluetooth" to { syncMenu() })
        actions.add("Змінити роль" to { askRole() })
        AlertDialog.Builder(this).setItems(actions.map { it.first }.toTypedArray()) { _, w -> actions[w].second() }.show()
    }

    private fun editPrices() {
        fun field(v: Int) = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("$v"); textSize = 18f }
        val c = field(Prices.cash); val k = field(Prices.card)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        body.addView(tv("Готівка, грн за підйом", 14f, CASH, true)); body.addView(c)
        body.addView(tv("Безнал, грн за підйом", 14f, CARD, true)); body.addView(k)
        body.addView(tv("Нові ціни діють для днів, які ви ще не заповнювали. Уже внесені дні зберігають свою ціну — її можна змінити у вікні дня.", 13f, MUTED).apply { setPadding(0, dp(8), 0, 0) })
        AlertDialog.Builder(this).setTitle("Ціни за підйом").setView(body)
            .setPositiveButton("Зберегти") { _, _ ->
                c.text.toString().toIntOrNull()?.let { if (it > 0) Prices.cash = it }
                k.text.toString().toIntOrNull()?.let { if (it > 0) Prices.card = it }
                Prices.save(this); render()
            }
            .setNegativeButton("Скасувати", null).show()
    }

    private fun payMonth() {
        val admin = role == ADMIN
        val todo = Cal.dayList(cur).map { it.key to Store.get(it.key) }.filter { (_, d) ->
            d.amount > 0 && (if (admin) !(d.payA && d.payAAmt == d.amount) else !(d.payO && d.payOAmt == d.amount))
        }
        if (todo.isEmpty()) { toast("За цей місяць немає днів, де потрібне ваше підтвердження оплати"); return }
        val total = todo.sumOf { it.second.amount }
        val (y, m) = Cal.months[cur]
        AlertDialog.Builder(this).setTitle("Оплата за ${Cal.MON[m]} $y")
            .setMessage("Підтвердити оплату ${money(total)} за ${todo.size} дн.?")
            .setPositiveButton("Підтвердити") { _, _ ->
                val now = System.currentTimeMillis()
                for ((k, _) in todo) {
                    val nd = Store.days.getOrPut(k) { Day() }
                    if (admin) { nd.payA = true; nd.payAAmt = nd.amount; nd.payAAt = now }
                    else { nd.payO = true; nd.payOAmt = nd.amount; nd.payOAt = now }
                }
                saved()
            }
            .setNegativeButton("Скасувати", null).show()
    }

    // ---------- UI ----------

    private fun tv(text: String, size: Float, color: Int = INK, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun rounded(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke > 0) setStroke(dp(stroke), strokeColor)
        }

    private fun btn(text: String, bg: Int, fg: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text; setTextColor(fg); textSize = 15f; isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(bg, 12)
        minHeight = dp(48)
        setOnClickListener { onClick() }
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // header
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(YELLOW)
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(tv("Облік підйомів", 22f, INK, true), lp(0, -2, 1f))
        roleTv = tv("", 13f, YELLOW, true).apply {
            background = rounded(INK, 20); setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { askRole() }
        }
        titleRow.addView(roleTv)
        head.addView(titleRow)

        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        prevBtn = btn("‹", INK, YELLOW) { if (cur > 0) { cur--; render() } }
        nextBtn = btn("›", INK, YELLOW) { if (cur < Cal.months.size - 1) { cur++; render() } }
        monthTv = tv("", 20f, INK, true).apply { gravity = Gravity.CENTER }
        nav.addView(prevBtn, lp(dp(52), dp(48)))
        nav.addView(monthTv, lp(0, -2, 1f))
        nav.addView(nextBtn, lp(dp(52), dp(48)))
        head.addView(nav)

        val kpi = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
        fun box(label: String, color: Int): Pair<TextView, TextView> {
            val b = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = rounded(INK, 12)
                setPadding(dp(10), dp(6), dp(10), dp(8))
            }
            b.addView(tv(label, 12f, Color.rgb(207, 201, 187)))
            val v = tv("0", 24f, color, true)
            b.addView(v)
            val sum = tv("0 грн", 13f, Color.WHITE, true)
            b.addView(sum)
            val l = lp(0, -2, 1f); l.setMargins(dp(3), 0, dp(3), 0)
            kpi.addView(b, l)
            return v to sum
        }
        box("Готівка", Color.rgb(126, 226, 157)).let { kCash = it.first; sCash = it.second }
        box("Безнал", Color.rgb(157, 189, 255)).let { kCard = it.first; sCard = it.second }
        box("Разом", YELLOW).let { kTotal = it.first; sTotal = it.second }
        head.addView(kpi)
        val payBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(Color.WHITE, 12)
            setPadding(dp(12), dp(8), dp(12), dp(10))
        }
        kPay = tv("", 16f, CASH, true)
        payBox.addView(kPay)
        payBar = View(this)
        val track = android.widget.FrameLayout(this).apply { background = rounded(GREY, 4) }
        track.addView(payBar, android.widget.FrameLayout.LayoutParams(0, dp(8)))
        val tl = lp(-1, dp(8)); tl.setMargins(0, dp(6), 0, dp(4))
        payBox.addView(track, tl)
        kUnpaid = tv("", 13f, INK, true)
        payBox.addView(kUnpaid)
        val pl = lp(-1, -2); pl.setMargins(dp(3), dp(10), dp(3), 0)
        head.addView(payBox, pl)
        kSigned = tv("", 13f, INK, true).apply { setPadding(dp(3), dp(2), 0, 0) }
        head.addView(kSigned)
        syncTv = tv("", 12f, INK).apply { setPadding(dp(3), dp(2), 0, 0) }
        head.addView(syncTv)
        root.addView(head)

        // stripe
        root.addView(View(this).apply { setBackgroundColor(INK) }, lp(-1, dp(5)))

        // column header
        root.addView(rowLayout(
            tv("Дата", 12f, MUTED, true), tv("Готівка", 12f, MUTED, true),
            tv("Безнал", 12f, MUTED, true), tv("Сума", 12f, MUTED, true), tv("Статус", 12f, MUTED, true)
        ).apply { setPadding(dp(14), dp(8), dp(14), dp(4)) })

        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(8), dp(8)) }
        scroll.addView(list)
        root.addView(scroll, lp(-1, 0, 1f))

        // bottom bar
        val bar = LinearLayout(this).apply { setPadding(dp(8), dp(8), dp(8), dp(10)); setBackgroundColor(Color.WHITE) }
        fun add(b: Button) { val l = lp(0, dp(52), 1f); l.setMargins(dp(4), 0, dp(4), 0); bar.addView(b, l) }
        add(btn("Оновити", INK, YELLOW) { cloudSync(false) })
        add(btn("Підсумок", GREY, INK) { showSummary() })
        add(btn("Ще…", GREY, INK) { moreMenu() })
        root.addView(bar)

        setContentView(root)
    }

    private fun rowLayout(vararg cells: TextView): LinearLayout {
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val w = floatArrayOf(1.1f, 1f, 1f, 1f, 1.5f)
        cells.forEachIndexed { i, c ->
            c.gravity = if (i == 0) Gravity.START or Gravity.CENTER_VERTICAL
            else if (i == 4) Gravity.CENTER else Gravity.END or Gravity.CENTER_VERTICAL
            if (i in 1..3) c.setPadding(0, 0, dp(8), 0)
            r.addView(c, lp(0, -2, w[i]))
        }
        return r
    }

    private fun render() {
        val (y, m) = Cal.months[cur]
        monthTv.text = "${Cal.MON[m]} $y" + if (y == 2026 && m == 11) "\nз 09.12.2026" else ""
        prevBtn.isEnabled = cur > 0; prevBtn.alpha = if (cur > 0) 1f else 0.3f
        nextBtn.isEnabled = cur < Cal.months.size - 1; nextBtn.alpha = if (nextBtn.isEnabled) 1f else 0.3f
        roleTv.text = when (role) { ADMIN -> "Адміністратор"; OPERATOR -> "Погрузчик"; else -> "Роль?" }
        val t = Cal.monthTotal(cur)
        kCash.text = "${t.cash}"; kCard.text = "${t.card}"; kTotal.text = "${t.total}"
        sCash.text = money(t.sumCash); sCard.text = money(t.sumCard); sTotal.text = money(t.sum)
        kPay.text = "Сплачено за ${Cal.MON[m].lowercase()}: ${money(t.paid)}" + if (t.sum > 0) " з ${money(t.sum)}" else ""
        kUnpaid.text = when {
            t.sum == 0 -> "Ціна: готівка ${money(Prices.cash)}, безнал ${money(Prices.card)} за підйом"
            t.half > 0 -> "Не сплачено: ${money(t.unpaid)}  (з них ${money(t.half)} чекає другого підтвердження)"
            else -> "Не сплачено: ${money(t.unpaid)}"
        }
        kUnpaid.setTextColor(if (t.unpaid > 0) RED else CASH)
        val track = payBar.parent as View
        track.post {
            val w = if (t.sum > 0) (track.width * t.paid.toLong() / t.sum).toInt() else 0
            payBar.layoutParams = payBar.layoutParams.apply { width = w }
            payBar.background = rounded(CASH, 4)
            payBar.requestLayout()
        }
        kSigned.text = if (t.filled == 0) "За цей місяць ще немає записів"
        else "Підписано днів: ${t.signed} з ${t.filled}"
        syncTv.text = when {
            Cloud.code(this) == null -> "Код журналу не вказано — «Ще» → «Код журналу»"
            cloudLine.isNotEmpty() -> cloudLine
            Store.lastSync == 0L -> "Синхронізації ще не було"
            else -> "Остання синхронізація: " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(Store.lastSync))
        }

        list.removeAllViews()
        val today = Cal.today()
        for (x in Cal.dayList(cur)) {
            val d = Store.get(x.key)
            val wd = Cal.weekday(x.y, x.m, x.d)
            val we = wd == 0 || wd == 6
            val date = tv("${Cal.pad(x.d)}  ${Cal.DOW[wd]}", 15f, if (we) RED else INK, true)
            fun n(v: Int, c: Int) = tv("$v", 17f, if (v == 0) Color.rgb(200, 196, 186) else c, true)
            val sign = when (d.status()) {
                2 -> "<font color='#1d7a3a'><b>✓ Підписано</b></font>"
                3 -> "<font color='#b3261e'><b>Змінено</b></font>"
                1 -> "<font color='#66625a'>Чекає підпису</font>"
                else -> ""
            }
            val pay = when (d.payStatus()) {
                3 -> "<font color='#1d7a3a'><b>Оплачено</b></font>"
                2 -> "<font color='#b26a00'><b>Оплата 1 з 2</b></font>"
                4 -> "<font color='#b3261e'><b>Сума змінена</b></font>"
                1 -> "<font color='#66625a'>Не оплачено</font>"
                else -> ""
            }
            val st = TextView(this).apply {
                textSize = 12f
                text = Html.fromHtml(listOf(sign, pay).filter { it.isNotEmpty() }.joinToString("<br>"))
            }
            val sumTv = tv(if (d.amount == 0) "—" else money(d.amount), 13f,
                if (d.amount == 0) Color.rgb(200, 196, 186) else INK, true)
            val row = rowLayout(date, n(d.cash, CASH), n(d.card, CARD), sumTv, st).apply {
                setPadding(dp(8), dp(10), dp(6), dp(10))
                minimumHeight = dp(52)
                background = rounded(if (we) GREY else Color.WHITE, 12,
                    if (x.key == today) 2 else 1, if (x.key == today) YELLOW else Color.rgb(220, 216, 205))
                setOnClickListener { openDay(x) }
            }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(row)
            if (d.note.isNotBlank()) box.addView(tv("   " + d.note, 12f, MUTED).apply { setPadding(dp(8), dp(2), 0, 0) })
            val l = lp(-1, -2); l.setMargins(0, dp(3), 0, dp(3))
            list.addView(box, l)
        }
    }

    // ---------- roles ----------

    private fun askRole() {
        AlertDialog.Builder(this)
            .setTitle("Хто користується цим телефоном?")
            .setItems(arrayOf("Адміністратор — вношу підйоми", "Погрузчик — підписую підйоми")) { _, w ->
                role = if (w == 0) ADMIN else OPERATOR
                getSharedPreferences("log", 0).edit().putString("role", role).apply()
                render()
                ensureCode()
            }
            .setCancelable(role != null)
            .show()
    }

    // ---------- day dialogs ----------

    private fun openDay(x: Cal.D) {
        when (role) {
            ADMIN -> editDay(x)
            OPERATOR -> signDay(x)
            else -> askRole()
        }
    }

    private fun stepper(label: String, start: Int, color: Int, onChange: (Int) -> Unit): LinearLayout {
        var v = start
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(BG, 12); setPadding(dp(8), dp(8), dp(8), dp(10))
        }
        box.addView(tv(label, 14f, color, true))
        val num = tv("$v", 36f, color, true)
        box.addView(num)
        val btns = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val minus = btn("−", Color.rgb(107, 103, 95), Color.WHITE) {
            if (v > 0) { v--; num.text = "$v"; onChange(v) }
        }
        val plus = btn("+", color, Color.WHITE) { v++; num.text = "$v"; onChange(v) }
        minus.textSize = 24f; plus.textSize = 24f
        val l1 = lp(dp(60), dp(52)); l1.setMargins(dp(4), 0, dp(4), 0)
        btns.addView(minus, l1)
        btns.addView(plus, LinearLayout.LayoutParams(l1))
        box.addView(btns)
        return box
    }

    private fun dayTitle(x: Cal.D) = "${Cal.pad(x.d)}.${Cal.pad(x.m + 1)}.${x.y}, ${Cal.DOW[Cal.weekday(x.y, x.m, x.d)]}"

    private fun editDay(x: Cal.D) {
        val d = Store.get(x.key)
        var cash = d.cash
        var card = d.card
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val steps = LinearLayout(this)
        val l = lp(0, -2, 1f); l.setMargins(dp(4), 0, dp(4), 0)
        steps.addView(stepper("Готівка", cash, CASH) { cash = it; stepHook() }, l)
        steps.addView(stepper("Безнал", card, CARD) { card = it; stepHook() }, LinearLayout.LayoutParams(l))
        body.addView(steps)
        // prices and sum
        fun priceField(v: Int) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setText("$v"); textSize = 16f; gravity = Gravity.END
        }
        val pCash = priceField(d.pc)
        val pCard = priceField(d.pk)
        val prices = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        prices.addView(tv("Ціна гот.", 13f, CASH, true)); prices.addView(pCash, lp(0, -2, 1f))
        prices.addView(tv("  безнал", 13f, CARD, true)); prices.addView(pCard, lp(0, -2, 1f))
        prices.addView(tv(" грн", 13f, MUTED))
        body.addView(prices)
        val sumTv = tv("", 18f, INK, true).apply { setPadding(0, dp(4), 0, 0) }
        body.addView(sumTv)
        fun price(e: EditText, def: Int) = e.text.toString().trim().toIntOrNull()?.takeIf { it >= 0 } ?: def
        fun amountNow() = cash * price(pCash, d.pc) + card * price(pCard, d.pk)
        val payBox = CheckBox(this).apply { textSize = 15f; isChecked = d.payA }
        fun upd() {
            val a = amountNow()
            sumTv.text = "Сума: ${money(a)}  (гот. ${money(cash * price(pCash, d.pc))}, безнал ${money(card * price(pCard, d.pk))})"
            payBox.text = "Підтверджую оплату ${money(a)}"
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { upd() }
        }
        pCash.addTextChangedListener(watcher); pCard.addTextChangedListener(watcher)
        stepHook = { upd() }
        upd()
        body.addView(payBox)
        val opPay = when {
            d.payO && d.payOAmt == d.amount -> "Погрузчик підтвердив оплату ${money(d.payOAmt)}"
            d.payO -> "Погрузчик підтверджував ${money(d.payOAmt)}, але сума змінилась"
            else -> "Погрузчик ще не підтвердив оплату"
        }
        body.addView(tv(opPay, 13f, if (d.payO && d.payOAmt == d.amount) CASH else MUTED))
        val note = EditText(this).apply { hint = "Примітка: клієнт, авто, вантаж…"; setText(d.note); textSize = 16f }
        body.addView(note)
        val st = when (d.status()) {
            2 -> "Цей день уже підписано. Якщо змінити цифри, погрузчик має підписати знову."
            3 -> "Цифри змінено після підпису — потрібен новий підпис."
            else -> ""
        }
        if (st.isNotEmpty()) body.addView(tv(st, 13f, RED).apply { setPadding(0, dp(8), 0, 0) })
        if (d.signed && d.sig.isNotBlank()) {
            body.addView(tv("Підпис погрузчика:", 13f, MUTED).apply { setPadding(0, dp(8), 0, dp(4)) })
            body.addView(SignatureView(this, false).apply { load(d.sig) }, lp(-1, dp(110)))
        }
        AlertDialog.Builder(this)
            .setTitle(dayTitle(x))
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Зберегти") { _, _ ->
                val n = note.text.toString().trim()
                val pc = price(pCash, d.pc); val pk = price(pCard, d.pk)
                val nd = Store.days.getOrPut(x.key) { Day() }
                var changed = false
                val now = System.currentTimeMillis()
                if (cash != d.cash || card != d.card || n != d.note || pc != d.pc || pk != d.pk || (nd.editAt == 0L && (cash + card) > 0)) {
                    nd.cash = cash; nd.card = card; nd.note = n; nd.priceCash = pc; nd.priceCard = pk
                    nd.editAt = now; changed = true
                }
                val a = nd.amount
                if (payBox.isChecked != nd.payA || (payBox.isChecked && nd.payAAmt != a)) {
                    nd.payA = payBox.isChecked; nd.payAAmt = if (payBox.isChecked) a else 0; nd.payAAt = now; changed = true
                }
                if (changed) saved()
            }
            .setNegativeButton("Скасувати", null)
            .setOnDismissListener { stepHook = {} }
            .show()
    }

    private fun signDay(x: Cal.D) {
        val d = Store.get(x.key)
        if (d.total == 0 && !d.signed) {
            Toast.makeText(this, "За цей день ще немає підйомів. Натисніть «Оновити».", Toast.LENGTH_LONG).show()
            return
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        body.addView(tv("Готівка: ${d.cash} × ${money(d.pc)} = ${money(d.sumCash)}", 16f, CASH, true))
        body.addView(tv("Безнал: ${d.card} × ${money(d.pk)} = ${money(d.sumCard)}", 16f, CARD, true))
        body.addView(tv("Сума: ${money(d.amount)}  (підйомів ${d.total})", 18f, INK, true))
        if (d.note.isNotBlank()) body.addView(tv("Примітка: ${d.note}", 14f, MUTED))
        val payBox = CheckBox(this).apply {
            textSize = 15f; isChecked = d.payO
            text = if (d.payO && d.payOAmt != d.amount) "Підтверджую оплату ${money(d.amount)} (раніше було ${money(d.payOAmt)} — зніміть і поставте знову)"
            else "Підтверджую оплату ${money(d.amount)}"
            setOnCheckedChangeListener { _, on ->
                val nd = Store.days.getOrPut(x.key) { Day() }
                nd.payO = on; nd.payOAmt = if (on) nd.amount else 0; nd.payOAt = System.currentTimeMillis()
                text = "Підтверджую оплату ${money(nd.amount)}"
                saved()
            }
        }
        body.addView(payBox)
        body.addView(tv(when {
            d.payA && d.payAAmt == d.amount -> "Адміністратор підтвердив оплату ${money(d.payAAmt)}"
            d.payA -> "Адміністратор підтверджував ${money(d.payAAmt)}, але сума змінилась"
            else -> "Адміністратор ще не підтвердив оплату"
        }, 13f, if (d.payA && d.payAAmt == d.amount) CASH else MUTED))
        val status = d.status()
        if (status == 3) body.addView(tv("Адміністратор змінив цифри після вашого підпису (було: готівка ${d.sigCash}, безнал ${d.sigCard}).", 13f, RED).apply { setPadding(0, dp(6), 0, 0) })
        val signedNow = status == 2
        body.addView(tv(if (signedNow) "Ваш підпис:" else "Підпишіть пальцем:", 14f, INK, true).apply { setPadding(0, dp(10), 0, dp(4)) })
        val pad = SignatureView(this, !signedNow)
        if (signedNow) pad.load(d.sig)
        pad.background = rounded(Color.WHITE, 8, 1, Color.rgb(200, 196, 186))
        body.addView(pad, lp(-1, dp(170)))

        val b = AlertDialog.Builder(this).setTitle(dayTitle(x)).setView(body)
        if (signedNow) {
            b.setPositiveButton("Закрити", null)
            b.setNeutralButton("Скасувати підпис") { _, _ ->
                val nd = Store.days.getOrPut(x.key) { Day() }
                nd.signed = false; nd.sig = ""; nd.sigAt = System.currentTimeMillis()
                saved()
            }
            b.show()
        } else {
            b.setPositiveButton("Підписати", null)
            b.setNegativeButton("Скасувати", null)
            b.setNeutralButton("Очистити", null)
            val dlg = b.create()
            dlg.setOnShowListener {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { pad.clear() }
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (pad.isEmpty) {
                        Toast.makeText(this, "Поставте підпис у полі", Toast.LENGTH_SHORT).show()
                    } else {
                        val nd = Store.days.getOrPut(x.key) { Day() }
                        nd.signed = true; nd.sigCash = nd.cash; nd.sigCard = nd.card
                        nd.sig = pad.export(); nd.sigAt = System.currentTimeMillis()
                        saved(); dlg.dismiss()
                    }
                }
            }
            dlg.show()
        }
    }

    // ---------- summary / share ----------

    private fun monthText(i: Int): String {
        val (y, m) = Cal.months[i]
        val sb = StringBuilder("Облік підйомів — ${Cal.MON[m]} $y\n")
        for (x in Cal.dayList(i)) {
            val d = Store.get(x.key)
            if (d.status() == 0) continue
            val s = when (d.status()) { 2 -> "підписано"; 3 -> "змінено після підпису"; else -> "без підпису" }
            val p = when (d.payStatus()) { 3 -> "оплачено"; 2 -> "оплату підтвердив один"; 4 -> "сума змінена після оплати"; else -> "не оплачено" }
            sb.append("${Cal.pad(x.d)}.${Cal.pad(x.m + 1)}: готівка ${d.cash} (${money(d.sumCash)}), безнал ${d.card} (${money(d.sumCard)}), сума ${money(d.amount)} — $s, $p\n")
        }
        val t = Cal.monthTotal(i)
        sb.append("РАЗОМ: готівка ${t.cash} підйомів (${money(t.sumCash)}), безнал ${t.card} (${money(t.sumCard)}), всього ${t.total} підйомів на ${money(t.sum)}.\n")
        sb.append("Оплачено: ${money(t.paid)}. Не оплачено: ${money(t.unpaid)}. Підписано днів ${t.signed} з ${t.filled}.")
        return sb.toString()
    }

    private fun shareMonth() {
        val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, monthText(cur)) }
        startActivity(Intent.createChooser(i, "Надіслати звіт за місяць"))
    }

    private fun showSummary() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        fun line(a: String, b: String, c: String, d: String, e: String, bold: Boolean, bg: Int) {
            val cells = arrayOf(a, b, c, d, e).map { tv(it, 13f, INK, bold) }.toTypedArray()
            body.addView(rowLayout(*cells).apply { setPadding(dp(4), dp(6), dp(4), dp(6)); setBackgroundColor(bg) })
        }
        fun g(v: Int) = money(v).removeSuffix(" грн")
        line("Місяць", "Гот.", "Безн.", "Сума, грн", "Оплач., грн", true, GREY)
        var c = 0; var k = 0; var sum = 0; var paid = 0
        Cal.months.forEachIndexed { i, (y, m) ->
            val t = Cal.monthTotal(i)
            c += t.cash; k += t.card; sum += t.sum; paid += t.paid
            line("${Cal.MON[m].take(3)} ${y % 100}", "${t.cash}", "${t.card}", g(t.sum), g(t.paid), false,
                if (i == cur) Color.rgb(253, 236, 179) else Color.WHITE)
        }
        line("УСЬОГО", "$c", "$k", g(sum), g(paid), true, YELLOW)
        body.addView(tv("Не оплачено всього: ${money(sum - paid)}", 15f, if (sum - paid > 0) RED else CASH, true).apply { setPadding(dp(4), dp(10), 0, 0) })
        AlertDialog.Builder(this).setTitle("Підсумок 09.12.2026 – 31.12.2027")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Закрити", null).show()
    }

    // ---------- Bluetooth sync ----------

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun withBt(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingBt = action
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            return
        }
        val a = adapter()
        if (a == null) { toast("На цьому телефоні немає Bluetooth"); return }
        if (!a.isEnabled) {
            toast("Увімкніть Bluetooth і натисніть ще раз")
            try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) {}
            return
        }
        action()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == REQ_BT) {
            val a = pendingBt; pendingBt = null
            if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED && a != null) withBt(a)
            else toast("Без дозволу Bluetooth синхронізація не працює")
        }
    }

    private fun syncMenu() = withBt {
        AlertDialog.Builder(this)
            .setTitle("Синхронізація по Bluetooth")
            .setMessage("Телефони мають бути спарені в налаштуваннях Bluetooth і поруч.\n\nНа одному телефоні натисніть «Чекати», на другому — «Підключитися».")
            .setPositiveButton("Підключитися") { _, _ -> chooseDevice() }
            .setNeutralButton("Чекати") { _, _ -> waitForPeer() }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun chooseDevice() {
        val a = adapter() ?: return
        val devs = a.bondedDevices?.toList() ?: emptyList()
        if (devs.isEmpty()) {
            toast("Немає спарених телефонів. Спочатку спарте їх у налаштуваннях Bluetooth.")
            return
        }
        val names = devs.map { (it.name ?: "Без назви") + "\n" + it.address }.toTypedArray()
        AlertDialog.Builder(this).setTitle("До якого телефону підключитися?")
            .setItems(names) { _, w -> connectTo(devs[w]) }
            .setNegativeButton("Скасувати", null).show()
    }

    private fun showWait(text: String, onCancel: () -> Unit) {
        waitDialog = AlertDialog.Builder(this).setTitle("Синхронізація").setMessage(text)
            .setNegativeButton("Скасувати") { _, _ -> onCancel() }
            .setCancelable(false).show()
    }

    private fun hideWait() { try { waitDialog?.dismiss() } catch (_: Exception) {}; waitDialog = null }

    private fun waitForPeer() {
        val a = adapter() ?: return
        val ss = try { a.listenUsingRfcommWithServiceRecord("LiftLog", APP_UUID) } catch (e: Exception) {
            toast("Не вдалося почати очікування: ${e.message}"); return
        }
        serverSocket = ss
        showWait("Чекаю підключення другого телефону (до 2 хвилин)…") { try { ss.close() } catch (_: Exception) {} }
        thread {
            var sock: BluetoothSocket? = null
            try {
                sock = ss.accept(120_000)
                try { ss.close() } catch (_: Exception) {}
                exchange(sock, server = true)
            } catch (e: Exception) {
                runOnUiThread { hideWait(); toast("З'єднання не відбулося") }
            } finally {
                try { sock?.close() } catch (_: Exception) {}
                serverSocket = null
            }
        }
    }

    private fun connectTo(dev: BluetoothDevice) {
        var sock: BluetoothSocket? = null
        showWait("Підключаюся до «${dev.name ?: dev.address}»…\nНа тому телефоні має бути натиснуто «Чекати».") {
            try { sock?.close() } catch (_: Exception) {}
        }
        thread {
            try {
                adapter()?.cancelDiscovery()
                val s = dev.createRfcommSocketToServiceRecord(APP_UUID)
                sock = s
                s.connect()
                exchange(s, server = false)
            } catch (e: Exception) {
                runOnUiThread { hideWait(); toast("Не вдалося підключитися. Перевірте, що на іншому телефоні натиснуто «Чекати».") }
            } finally {
                try { sock?.close() } catch (_: Exception) {}
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var r: T? = null
        val latch = CountDownLatch(1)
        runOnUiThread { try { r = block() } finally { latch.countDown() } }
        latch.await()
        @Suppress("UNCHECKED_CAST")
        return r as T
    }

    private fun send(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size); out.write(bytes); out.flush()
    }

    private fun receive(inp: DataInputStream): String {
        val n = inp.readInt()
        if (n < 0 || n > 20_000_000) throw IllegalStateException("bad size")
        val buf = ByteArray(n); inp.readFully(buf)
        return String(buf, Charsets.UTF_8)
    }

    /** Client sends its data, server merges and sends back the merged log, client merges and acknowledges. */
    private fun exchange(sock: BluetoothSocket, server: Boolean) {
        val out = DataOutputStream(sock.outputStream)
        val inp = DataInputStream(sock.inputStream)
        if (server) {
            val theirs = Store.parse(org.json.JSONObject(receive(inp)))
            val mine = onMain { Store.merge(theirs); Store.toJson().toString() }
            send(out, mine)
            inp.readByte() // wait for acknowledgement before closing
        } else {
            send(out, onMain { Store.toJson().toString() })
            val theirs = Store.parse(org.json.JSONObject(receive(inp)))
            onMain { Store.merge(theirs) }
            out.writeByte(1); out.flush()
            Thread.sleep(400)
        }
        onMain {
            Store.lastSync = System.currentTimeMillis()
            hideWait(); saved()
            toast("Синхронізовано по Bluetooth ✓")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

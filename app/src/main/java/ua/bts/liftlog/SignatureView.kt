package ua.bts.liftlog

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View

/**
 * Finger signature. Stored as text: strokes separated by "|", points "x,y;x,y" scaled to 0..1000,
 * so the same signature draws at any size on either phone.
 */
class SignatureView(ctx: Context, private val editable: Boolean) : View(ctx) {
    private val strokes = ArrayList<ArrayList<FloatArray>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(16, 40, 120); style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val line = Paint().apply { color = Color.rgb(200, 196, 186); strokeWidth = 2f }

    val isEmpty get() = strokes.none { it.size > 1 }

    fun clear() { strokes.clear(); invalidate() }

    fun load(s: String) {
        strokes.clear()
        if (s.isNotBlank()) for (st in s.split("|")) {
            val pts = ArrayList<FloatArray>()
            for (p in st.split(";")) {
                val xy = p.split(",")
                if (xy.size == 2) {
                    val x = xy[0].toFloatOrNull(); val y = xy[1].toFloatOrNull()
                    if (x != null && y != null) pts.add(floatArrayOf(x / 1000f, y / 1000f))
                }
            }
            if (pts.isNotEmpty()) strokes.add(pts)
        }
        invalidate()
    }

    fun export(): String = strokes.filter { it.size > 1 }.joinToString("|") { st ->
        st.joinToString(";") { "${(it[0] * 1000).toInt()},${(it[1] * 1000).toInt()}" }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable || width == 0 || height == 0) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        val x = (e.x / width).coerceIn(0f, 1f); val y = (e.y / height).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> strokes.add(arrayListOf(floatArrayOf(x, y)))
            MotionEvent.ACTION_MOVE -> {
                val st = strokes.lastOrNull() ?: return true
                val last = st.last()
                // keep the saved signature small: skip points closer than ~0.6% of the pad
                if (Math.abs(last[0] - x) + Math.abs(last[1] - y) > 0.006f) st.add(floatArrayOf(x, y))
            }
        }
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(Color.WHITE)
        c.drawLine(w * 0.06f, h * 0.8f, w * 0.94f, h * 0.8f, line)
        paint.strokeWidth = Math.max(3f, h / 40f)
        for (st in strokes) {
            if (st.isEmpty()) continue
            val p = Path()
            p.moveTo(st[0][0] * w, st[0][1] * h)
            for (i in 1 until st.size) p.lineTo(st[i][0] * w, st[i][1] * h)
            c.drawPath(p, paint)
        }
    }
}

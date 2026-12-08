package kr.barox.alarm

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object C {
    const val BG = 0xFFF6F4EF.toInt()
    const val INK = 0xFF1F2328.toInt()
    const val SUB = 0xFF6B7078.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val ACCENT = 0xFF1F4E79.toInt()
    const val O = 0xFF2E7D5B.toInt()
    const val X = 0xFFB3402E.toInt()
    const val LINE = 0xFFE2DED6.toInt()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.text(s: String, size: Float = 16f, color: Int = C.INK, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.25f)
    }

fun Context.roundBg(color: Int, radiusDp: Int = 12, strokeColor: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

fun Context.bigButton(label: String, bg: Int, fg: Int = Color.WHITE, size: Float = 18f, onClick: (View) -> Unit): Button =
    Button(this).apply {
        text = label
        textSize = size
        isAllCaps = false
        setTextColor(fg)
        typeface = Typeface.DEFAULT_BOLD
        background = roundBg(bg, 14)
        setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener(onClick)
    }

fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = roundBg(C.CARD, 14, C.LINE)
    setPadding(dp(16), dp(14), dp(16), dp(14))
}

fun lp(w: Int = LinearLayout.LayoutParams.MATCH_PARENT, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f, top: Int = 0): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top }

/** 여러 개 중 하나를 고르는 버튼 줄 */
class Segmented(ctx: Context, private val labels: List<String>, initial: Int, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    private val buttons = mutableListOf<TextView>()
    var selected = initial
        private set

    init {
        orientation = HORIZONTAL
        labels.forEachIndexed { i, s ->
            val b = ctx.text(s, 15f).apply {
                gravity = Gravity.CENTER
                setPadding(ctx.dp(6), ctx.dp(10), ctx.dp(6), ctx.dp(10))
                setOnClickListener { select(i); onPick(i) }
            }
            addView(b, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (i < labels.size - 1) ctx.dp(6) else 0 })
            buttons.add(b)
        }
        select(initial)
    }

    fun select(i: Int) {
        selected = i
        buttons.forEachIndexed { j, b ->
            val on = j == i
            b.background = context.roundBg(if (on) C.ACCENT else C.CARD, 10, if (on) null else C.LINE)
            b.setTextColor(if (on) Color.WHITE else C.INK)
            b.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }
}

/** 여러 개를 켜고 끄는 칩 줄 */
class ChipRow(ctx: Context, private val labels: List<String>, initial: Set<String>, private val onChange: (Set<String>) -> Unit) : LinearLayout(ctx) {
    private val chosen = initial.toMutableSet()
    private val views = mutableMapOf<String, TextView>()

    init {
        orientation = VERTICAL
        labels.chunked(4).forEach { rowLabels ->
            val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
            rowLabels.forEach { s ->
                val v = ctx.text(s, 14f).apply {
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(4), ctx.dp(9), ctx.dp(4), ctx.dp(9))
                    setOnClickListener { toggle(s) }
                }
                row.addView(v, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ctx.dp(6) })
                views[s] = v
            }
            repeat(4 - rowLabels.size) { row.addView(View(ctx), LayoutParams(0, 1, 1f).apply { marginEnd = ctx.dp(6) }) }
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(6) })
        }
        refresh()
    }

    fun current(): Set<String> = chosen.toSet()

    fun set(s: Set<String>) { chosen.clear(); chosen.addAll(s); refresh(); onChange(current()) }

    private fun toggle(s: String) {
        if (s in chosen) { if (chosen.size > 1) chosen.remove(s) } else chosen.add(s)
        refresh(); onChange(current())
    }

    private fun refresh() {
        views.forEach { (s, v) ->
            val on = s in chosen
            v.background = context.roundBg(if (on) C.ACCENT else C.CARD, 10, if (on) null else C.LINE)
            v.setTextColor(if (on) Color.WHITE else C.INK)
        }
    }
}

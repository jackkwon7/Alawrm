package kr.barox.alarm

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 오답노트: 알람에서 틀린 지문 모음 (많이 틀린 순) */
class WrongNoteActivity : Activity() {

    private var filter: String? = null
    private val revealed = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    private var scrollRef: ScrollView? = null

    private fun render() {
        val keepY = scrollRef?.scrollY ?: 0
        val scroll = ScrollView(this).apply { setBackgroundColor(C.BG) }
        scrollRef = scroll
        scroll.post { scroll.scrollTo(0, keepY) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(28))
        }
        scroll.addView(col)
        setContentView(scroll)

        val counts = WrongNote.counts(this)
        val byId = QuestionBank.all(this).associateBy { it.id }
        val all = counts.keys.mapNotNull { byId[it] }
        col.addView(text("오답노트", 26f, C.INK, true))
        col.addView(text("틀린 지문 ${all.size}개 · 많이 틀린 순 · 정답은 눌러서 확인", 14f, C.SUB), lp(top = dp(2)))

        // 과목 필터
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val fr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        (listOf<String?>(null) + SUBJECTS).forEach { s ->
            val n = if (s == null) all.size else all.count { it.subject == s }
            val on = filter == s
            val b = text("${s ?: "전체"} $n", 14f, if (on) Color.WHITE else C.INK).apply {
                background = roundBg(if (on) C.ACCENT else C.CARD, 16, if (on) null else C.LINE)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener { filter = s; render() }
            }
            fr.addView(b, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        hs.addView(fr)
        col.addView(hs, lp(top = dp(12)))

        val list = all.filter { filter == null || it.subject == filter }
            .sortedWith(compareByDescending<OxItem> { counts[it.id] ?: 0 }.thenBy { it.id })
        if (list.isEmpty()) {
            col.addView(text("아직 틀린 지문이 없어요.", 15f, C.SUB), lp(top = dp(24)))
        }
        list.forEach { item -> col.addView(itemCard(item, counts[item.id] ?: 0), lp(top = dp(10))) }

        if (all.isNotEmpty()) {
            col.addView(bigButton("오답노트 비우기", C.CARD, C.X, 15f) {
                AlertDialog.Builder(this)
                    .setMessage("오답노트를 모두 비울까요?")
                    .setPositiveButton("비우기") { _, _ -> WrongNote.clear(this); render() }
                    .setNegativeButton("취소", null)
                    .show()
            }.apply { background = roundBg(C.CARD, 14, C.X) }, lp(top = dp(24)))
        }
    }

    private fun itemCard(item: OxItem, n: Int): LinearLayout {
        val c = card()
        c.addView(text("${item.subject} · ${item.source()} · ${n}회 틀림", 12f, C.SUB))
        if (item.topic.isNotBlank()) c.addView(text(item.topic, 13f, C.ACCENT, true), lp(top = dp(2)))
        if (item.context.isNotBlank()) {
            c.addView(text("사례: " + item.context, 13f, C.SUB), lp(top = dp(4)))
        }
        c.addView(text(item.text, 15f), lp(top = dp(6)))
        val show = item.id in revealed
        val ans: TextView = text(
            if (show) "정답 " + (if (item.answer) "O" else "X") else "정답 보기",
            15f, if (!show) C.ACCENT else if (item.answer) C.O else C.X, true
        ).apply {
            setPadding(0, dp(8), 0, 0)
            setOnClickListener { if (item.id in revealed) revealed.remove(item.id) else revealed.add(item.id); render() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ans, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(text("외웠어요 ✓", 13f, C.SUB).apply {
            setPadding(dp(8), dp(8), 0, 0)
            setOnClickListener { WrongNote.remove(this@WrongNoteActivity, item.id); render() }
        })
        c.addView(row)
        return c
    }
}

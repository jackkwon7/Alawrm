package kr.barox.alarm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private var editing: Alarm? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        Scheduler.rescheduleAll(this)
    }

    override fun onResume() {
        super.onResume()
        val e = editing
        if (e != null) showEditor(e) else showList()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null) { editing = null; showList() } else super.onBackPressed()
    }

    private fun page(): LinearLayout {
        val scroll = ScrollView(this).apply { setBackgroundColor(C.BG); isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(28))
        }
        scroll.addView(col)
        setContentView(scroll)
        return col
    }

    // ───────── 목록 ─────────
    private fun showList() {
        editing = null
        val col = page()
        col.addView(text("변시 OX 알람", 26f, C.INK, true))
        val total = QuestionBank.all(this).size
        col.addView(text("13~15회 기출 지문 ${total}개", 14f, C.SUB), lp(top = dp(2)))

        addWarnings(col)

        val alarms = AlarmStore.load(this)
        val next = alarms.mapNotNull { a -> Scheduler.nextTrigger(a)?.let { it to a } }.minByOrNull { it.first }
        if (next != null) {
            col.addView(text("다음 알람: " + untilText(next.first), 15f, C.ACCENT, true), lp(top = dp(14)))
        }

        if (alarms.isEmpty()) {
            col.addView(text("아직 알람이 없어요. 아래에서 추가해 주세요.", 15f, C.SUB), lp(top = dp(24)))
        }
        alarms.forEach { a -> col.addView(alarmRow(a), lp(top = dp(10))) }

        col.addView(bigButton("+ 알람 추가", C.ACCENT) {
            showEditor(Alarm(AlarmStore.newId(this)))
        }, lp(top = dp(18)))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("오답노트", C.CARD, C.INK, 16f) {
            startActivity(Intent(this, WrongNoteActivity::class.java))
        }.apply { background = roundBg(C.CARD, 14, C.LINE) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        row.addView(bigButton("연습 풀기", C.CARD, C.INK, 16f) {
            val a = Alarm(-1, count = 5, targetPct = 80, timeLimitSec = 0)
            practice(a)
        }.apply { background = roundBg(C.CARD, 14, C.LINE) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        col.addView(row, lp(top = dp(10)))

        // 과목별 누적 정답률
        val stats = Stats.summary(this).filter { it.third > 0 }
        if (stats.isNotEmpty()) {
            val c = card()
            c.addView(text("누적 정답률", 14f, C.SUB, true))
            stats.forEach { (s, ok, t) ->
                c.addView(text("$s  ${ok * 100 / t}%  ($ok/$t)", 15f), lp(top = dp(4)))
            }
            col.addView(c, lp(top = dp(16)))
        }
    }

    private fun untilText(t: Long): String {
        val mins = ((t - System.currentTimeMillis()) / 60000).coerceAtLeast(0)
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = t }
        val hm = String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
        val h = mins / 60; val m = mins % 60
        return "$hm (" + (if (h > 0) "${h}시간 " else "") + "${m}분 후)"
    }

    private fun alarmRow(a: Alarm): View {
        val c = card()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(text(a.timeText(), 34f, if (a.enabled) C.INK else C.SUB, true))
        left.addView(text(a.daysText(), 14f, C.SUB))
        top.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(this).apply {
            isChecked = a.enabled
            setOnCheckedChangeListener { _, on ->
                a.enabled = on
                AlarmStore.upsert(this@MainActivity, a)
                Scheduler.schedule(this@MainActivity, a)
                if (on) Scheduler.nextTrigger(a)?.let { toast(untilText(it) + "에 울려요") }
                showList()
            }
        }
        top.addView(sw)
        c.addView(top)
        val subj = if (a.subjects.size == SUBJECTS.size) "전 과목" else a.subjects.sortedBy { SUBJECTS.indexOf(it) }.joinToString("·")
        val lim = if (a.timeLimitSec > 0) " · ${a.timeLimitSec}초" else ""
        c.addView(text("${a.count}문항 · 목표 ${a.required()}개$lim · 볼륨 ${a.volumePct}%\n$subj", 13f, C.SUB), lp(top = dp(6)))
        c.setOnClickListener { showEditor(a.copy(subjects = a.subjects.toMutableSet())) }
        return c
    }

    private fun addWarnings(col: LinearLayout) {
        val warns = mutableListOf<Pair<String, () -> Unit>>()
        if (Build.VERSION.SDK_INT >= 34) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.canUseFullScreenIntent()) warns.add("잠금화면 위로 알람 화면을 띄우려면 '전체 화면 알림'을 허용해 주세요." to {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            })
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) warns.add("알림 권한이 꺼져 있어요. 켜야 알람 화면이 떠요." to {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        })
        if (!Scheduler.canExact(this)) warns.add("정확한 시간에 울리려면 '알람 및 리마인더' 권한을 허용해 주세요." to {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        })
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) warns.add("배터리 최적화에서 이 앱을 '제한 없음'으로 바꾸면 더 확실하게 울려요." to {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        warns.forEach { (msg, act) ->
            val c = card().apply { background = roundBg(0xFFFFF3D6.toInt(), 12, 0xFFE8C66A.toInt()) }
            c.addView(text(msg + "  ›", 14f, C.INK))
            c.setOnClickListener { try { act() } catch (e: Exception) { toast("설정 화면을 열 수 없어요") } }
            col.addView(c, lp(top = dp(10)))
        }
    }

    // ───────── 편집 ─────────
    private fun section(col: LinearLayout, title: String) {
        col.addView(text(title, 14f, C.SUB, true), lp(top = dp(20)))
    }

    private fun showEditor(a: Alarm) {
        editing = a
        val col = page()
        val isNew = AlarmStore.get(this, a.id) == null
        col.addView(text(if (isNew) "알람 추가" else "알람 편집", 22f, C.INK, true))

        // 시간
        val timeView = text(a.timeText(), 52f, C.ACCENT, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, h, m ->
                    a.hour = h; a.minute = m; text = a.timeText()
                }, a.hour, a.minute, true).show()
            }
        }
        col.addView(timeView, lp(top = dp(8)))
        col.addView(text("시간을 눌러 바꾸기", 12f, C.SUB).apply { gravity = Gravity.CENTER }, lp())

        // 요일
        section(col, "반복 요일 (아무것도 안 고르면 1회)")
        col.addView(dayRow(a), lp(top = dp(6)))

        // 과목
        section(col, "과목")
        lateinit var chips: ChipRow
        val groupRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val groupChoices = listOf("전체" to SUBJECTS) + GROUPS.map { it.key to it.value }
        groupChoices.forEachIndexed { i, (name, subs) ->
            val b = text(name, 14f, C.ACCENT, true).apply {
                gravity = Gravity.CENTER
                background = roundBg(C.CARD, 10, C.ACCENT)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { chips.set(subs.toSet()) }
            }
            groupRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        col.addView(groupRow, lp(top = dp(6)))
        val counts = QuestionBank.countBySubject(this)
        val countView = text("", 12f, C.SUB)
        chips = ChipRow(this, SUBJECTS, a.subjects) { s ->
            a.subjects = s.toMutableSet()
            countView.text = "선택한 과목 지문 ${s.sumOf { counts[it] ?: 0 }}개"
        }
        countView.text = "선택한 과목 지문 ${a.subjects.sumOf { counts[it] ?: 0 }}개"
        col.addView(chips, lp(top = dp(8)))
        col.addView(countView, lp())

        // 문항 수 + 목표 정답률
        section(col, "문항 수")
        val counts3 = listOf(1, 5, 10)
        val targets = listOf(60, 70, 80, 90, 100)
        val reqView = text("", 13f, C.SUB)
        lateinit var targetSeg: Segmented
        fun refreshReq() {
            reqView.text = if (a.count == 1) "1문항 모드는 그 문제를 맞혀야 해제돼요"
            else "${a.count}문항 중 ${a.required()}개 이상 맞히면 해제"
            targetSeg.alpha = if (a.count == 1) 0.35f else 1f
            targetSeg.isEnabled = a.count != 1
        }
        col.addView(Segmented(this, counts3.map { "${it}문항" }, counts3.indexOf(a.count).coerceAtLeast(0)) { i ->
            a.count = counts3[i]; refreshReq()
        }, lp(top = dp(6)))
        section(col, "목표 정답률")
        val tIdx = targets.indexOf(a.targetPct).let { if (it < 0) 2 else it }
        targetSeg = Segmented(this, targets.map { "$it%" }, tIdx) { i ->
            if (a.count != 1) { a.targetPct = targets[i] } else targetSeg.select(targets.indexOf(a.targetPct).coerceAtLeast(0))
            refreshReq()
        }
        col.addView(targetSeg, lp(top = dp(6)))
        col.addView(reqView, lp(top = dp(4)))
        refreshReq()

        // 제한시간
        section(col, "문항당 제한시간 (넘기면 오답)")
        val limits = listOf(0, 10, 20, 30, 60)
        col.addView(Segmented(this, limits.map { if (it == 0) "없음" else "${it}초" }, limits.indexOf(a.timeLimitSec).coerceAtLeast(0)) { i ->
            a.timeLimitSec = limits[i]
        }, lp(top = dp(6)))

        // 볼륨
        section(col, "알람 볼륨")
        val volLabel = text("${a.volumePct}%", 16f, C.INK, true)
        col.addView(volLabel, lp(top = dp(4)))
        val seek = SeekBar(this).apply {
            max = 5   // 100,110,…,150
            progress = ((a.volumePct - 100) / 10).coerceIn(0, 5)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    a.volumePct = 100 + p * 10
                    volLabel.text = "${a.volumePct}%" + if (a.volumePct > 100) "  (증폭)" else ""
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        col.addView(seek, lp(top = dp(4)))
        col.addView(text("100% 초과분은 소리를 디지털로 키워요. 울릴 때 알람 볼륨은 자동으로 최대가 돼요.", 12f, C.SUB), lp())

        // 무입력 재울림
        section(col, "손을 떼면 다시 울리기까지")
        val idles = listOf(15, 30, 60)
        col.addView(Segmented(this, idles.map { "${it}초" }, idles.indexOf(a.idleSec).let { if (it < 0) 1 else it }) { i ->
            a.idleSec = idles[i]
        }, lp(top = dp(6)))

        // 버튼
        col.addView(bigButton("저장", C.ACCENT) {
            a.enabled = true
            AlarmStore.upsert(this, a)
            Scheduler.schedule(this, a)
            Scheduler.nextTrigger(a)?.let { toast(untilText(it) + "에 울려요") }
            editing = null
            showList()
        }, lp(top = dp(28)))
        col.addView(bigButton("이 설정으로 연습해 보기", C.CARD, C.ACCENT, 16f) { practice(a) }
            .apply { background = roundBg(C.CARD, 14, C.ACCENT) }, lp(top = dp(10)))
        if (!isNew) {
            col.addView(bigButton("삭제", C.CARD, C.X, 16f) {
                AlertDialog.Builder(this)
                    .setMessage("이 알람을 삭제할까요?")
                    .setPositiveButton("삭제") { _, _ ->
                        Scheduler.cancel(this, a.id)
                        AlarmStore.delete(this, a.id)
                        editing = null
                        showList()
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }.apply { background = roundBg(C.CARD, 14, C.X) }, lp(top = dp(10)))
        }
        col.addView(bigButton("취소", C.BG, C.SUB, 15f) { editing = null; showList() }, lp(top = dp(6)))
    }

    private fun dayRow(a: Alarm): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val views = mutableListOf<TextView>()
        fun paint() {
            views.forEachIndexed { i, v ->
                val on = a.days and (1 shl i) != 0
                v.background = roundBg(if (on) C.ACCENT else C.CARD, 20, if (on) null else C.LINE)
                v.setTextColor(if (on) Color.WHITE else if (i >= 5) C.X else C.INK)
            }
        }
        DAY_NAMES.forEachIndexed { i, d ->
            val v = text(d, 15f).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { a.days = a.days xor (1 shl i); paint() }
            }
            views.add(v)
            row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(5) })
        }
        paint()
        return row
    }

    private fun practice(a: Alarm) {
        // 연습 모드: 저장된 알람과 무관하게 임시 설정으로 풀기
        val tmp = a.copy(id = -99, subjects = a.subjects.toMutableSet())
        startActivity(
            Intent(this, QuizActivity::class.java)
                .putExtra("alarmJson", tmp.toJson().toString())
                .putExtra("test", true)
        )
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}

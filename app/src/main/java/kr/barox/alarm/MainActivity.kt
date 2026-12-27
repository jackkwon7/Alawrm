package kr.barox.alarm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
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
    private var inLock = false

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
        when {
            e != null -> showEditor(e)
            inLock -> showLockSettings()
            else -> showList()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null || inLock) { editing = null; inLock = false; showList() } else super.onBackPressed()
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
        inLock = false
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

        val lc = LockStore.load(this)
        val lockLabel = if (lc.enabled) "공부 잠금 · 켜짐" else "공부 잠금 설정"
        col.addView(bigButton(lockLabel, C.CARD, if (lc.enabled) C.O else C.INK, 16f) { showLockSettings() }
            .apply { background = roundBg(C.CARD, 14, C.LINE) }, lp(top = dp(10)))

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

    // ───────── 공부 잠금 ─────────
    private fun isAccessibilityOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, LockService::class.java)
        val full = cn.flattenToString()
        val short = cn.flattenToShortString()
        return s.split(':').any { it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }

    private fun openLockQuiz(c: LockConfig) {
        startActivity(
            Intent(this, QuizActivity::class.java)
                .putExtra("lock", true)
                .putExtra("alarmJson", LockStore.asAlarm(c).toJson().toString())
        )
    }

    private fun showLockSettings() {
        inLock = true
        editing = null
        val c = LockStore.load(this)
        LockStore.applyEmergency(this, c)
        val col = page()
        col.addView(text("공부 잠금", 22f, C.INK, true))
        col.addView(text("정해진 시간마다 OX를 풀지 않으면 다른 앱을 쓸 수 없어요. 전화·문자·긴급전화는 언제나 쓸 수 있어요.", 14f, C.SUB), lp(top = dp(2)))

        // 권한
        val accOn = isAccessibilityOn()
        val accCard = card().apply {
            background = roundBg(if (accOn) 0xFFE6F2EC.toInt() else 0xFFFFF3D6.toInt(), 12, if (accOn) null else 0xFFE8C66A.toInt())
        }
        accCard.addView(text(if (accOn) "접근성 권한 켜짐" else "접근성 권한을 켜 주세요  ›", 14f, C.INK, true))
        if (!accOn) {
            accCard.addView(text("설정 › 접근성 › 설치된 앱 › '변시 OX 알람 공부 잠금'을 켜요. 회색으로 막혀 있으면 설정 › 애플리케이션 › 변시 OX 알람 › 오른쪽 위 ⋮ › '제한된 설정 허용'을 먼저 눌러 주세요.", 12f, C.SUB), lp(top = dp(4)))
        }
        accCard.setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { toast("설정 화면을 열 수 없어요") }
        }
        col.addView(accCard, lp(top = dp(12)))

        // 상태
        val now = System.currentTimeMillis()
        val status = when {
            !c.enabled -> "꺼져 있어요"
            !LockStore.inWindow(c, now) -> "지금은 작동 시간이 아니에요 (${c.startHour}시~${c.endHour}시)"
            LockStore.isLocked(c, now) -> "지금 잠겨 있어요. 문제를 풀어 주세요"
            else -> "다음 잠금까지 ${(LockStore.dueAt(c, now) - now) / 60000 + 1}분"
        }
        col.addView(text(status, 17f, if (LockStore.isLocked(c, now)) C.X else C.ACCENT, true), lp(top = dp(16)))
        col.addView(bigButton(if (c.enabled) "지금 문제 풀기 (미리 풀면 주기가 다시 시작돼요)" else "이 설정으로 문제 풀어 보기", C.ACCENT, size = 16f) {
            openLockQuiz(c)
        }, lp(top = dp(10)))

        if (!c.enabled) {
            // 설정은 꺼져 있을 때만 바꿀 수 있음 (켜진 채로 바꾸면 쉽게 빠져나갈 수 있어서)
            section(col, "주기")
            val intervals = listOf(30, 60, 90, 120)
            col.addView(Segmented(this, intervals.map { "${it}분" }, intervals.indexOf(c.intervalMin).let { if (it < 0) 1 else it }) { i ->
                c.intervalMin = intervals[i]; LockStore.save(this, c)
            }, lp(top = dp(6)))

            section(col, "문항 수")
            val counts = listOf(5, 10, 15, 20)
            col.addView(Segmented(this, counts.map { "${it}문항" }, counts.indexOf(c.count).let { if (it < 0) 1 else it }) { i ->
                c.count = counts[i]; LockStore.save(this, c)
            }, lp(top = dp(6)))

            section(col, "목표 정답률")
            val targets = listOf(60, 70, 80, 90, 100)
            col.addView(Segmented(this, targets.map { "$it%" }, targets.indexOf(c.targetPct).let { if (it < 0) 2 else it }) { i ->
                c.targetPct = targets[i]; LockStore.save(this, c)
            }, lp(top = dp(6)))

            section(col, "작동 시간")
            val hourRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            hourRow.addView(bigButton("시작 ${c.startHour}시", C.CARD, C.INK, 15f) {
                TimePickerDialog(this, { _, h, _ -> c.startHour = h; LockStore.save(this, c); showLockSettings() }, c.startHour, 0, true).show()
            }.apply { background = roundBg(C.CARD, 14, C.LINE) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            hourRow.addView(bigButton("끝 ${c.endHour}시", C.CARD, C.INK, 15f) {
                TimePickerDialog(this, { _, h, _ -> c.endHour = h; LockStore.save(this, c); showLockSettings() }, c.endHour, 0, true).show()
            }.apply { background = roundBg(C.CARD, 14, C.LINE) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
            col.addView(hourRow, lp(top = dp(6)))

            section(col, "과목")
            col.addView(ChipRow(this, SUBJECTS, c.subjects) { s -> c.subjects = s.toMutableSet(); LockStore.save(this, c) }, lp(top = dp(6)))

            section(col, "잠금 중에도 쓸 앱")
            val names = appNames(c.allowed)
            col.addView(text(if (names.isEmpty()) "추가로 허용한 앱 없음" else names.joinToString(", "), 14f, C.INK), lp(top = dp(4)))
            col.addView(bigButton("허용 앱 고르기", C.CARD, C.ACCENT, 15f) { pickAllowedApps(c) }
                .apply { background = roundBg(C.CARD, 14, C.ACCENT) }, lp(top = dp(6)))

            col.addView(bigButton("공부 잠금 켜기", C.O) {
                if (!isAccessibilityOn()) { toast("먼저 접근성 권한을 켜 주세요"); return@bigButton }
                c.enabled = true
                c.lastSolved = System.currentTimeMillis()
                c.emergencyAt = 0
                LockStore.save(this, c)
                toast("${c.intervalMin}분 뒤 첫 잠금이 걸려요")
                showLockSettings()
            }, lp(top = dp(24)))
        } else {
            val subj = if (c.subjects.size == SUBJECTS.size) "전 과목" else c.subjects.sortedBy { SUBJECTS.indexOf(it) }.joinToString("·")
            col.addView(text("${c.intervalMin}분마다 ${c.count}문항 중 ${Math.ceil(c.count * c.targetPct / 100.0).toInt()}개 · ${c.startHour}시~${c.endHour}시 · $subj\n켜져 있는 동안에는 설정을 바꿀 수 없어요.", 13f, C.SUB), lp(top = dp(12)))
        }

        // 삭제 방지
        section(col, "삭제 방지")
        if (c.guard) {
            col.addView(text("켜져 있어요. 설정에서 이 앱을 지우거나 권한을 끄는 화면이 막혀요.", 14f, C.O), lp(top = dp(4)))
        } else {
            col.addView(text("켜면 이 앱의 삭제 화면, 접근성·기기 관리자 해제 화면이 막혀요. 며칠 써 보고 잘 작동하는 걸 확인한 다음에 켜는 걸 권해요.", 13f, C.SUB), lp(top = dp(4)))
            col.addView(bigButton("삭제 방지 켜기", C.CARD, C.ACCENT, 15f) {
                if (!isAccessibilityOn()) { toast("먼저 접근성 권한을 켜 주세요"); return@bigButton }
                if (!isAdminActive(this)) {
                    try {
                        startActivity(
                            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(this))
                                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "삭제 방지를 위해 필요해요. 끌 때는 앱의 비상 해제를 이용해 주세요.")
                        )
                        toast("기기 관리자를 활성화한 다음 다시 눌러 주세요")
                    } catch (e: Exception) { toast("기기 관리자 화면을 열 수 없어요") }
                    return@bigButton
                }
                AlertDialog.Builder(this)
                    .setMessage("삭제 방지를 켤까요? 끄려면 비상 해제를 요청하고 30분을 기다려야 해요.")
                    .setPositiveButton("켜기") { _, _ -> c.guard = true; LockStore.save(this, c); showLockSettings() }
                    .setNegativeButton("취소", null)
                    .show()
            }.apply { background = roundBg(C.CARD, 14, C.ACCENT) }, lp(top = dp(8)))
        }

        // 비상 해제
        if (c.enabled || c.guard) {
            section(col, "비상 해제")
            if (c.emergencyAt > 0) {
                val leftMin = (c.emergencyAt + LockStore.EMERGENCY_MS - now) / 60000 + 1
                col.addView(text("${leftMin}분 뒤에 공부 잠금과 삭제 방지가 모두 꺼져요.", 14f, C.X, true), lp(top = dp(4)))
                col.addView(bigButton("비상 해제 취소", C.CARD, C.INK, 15f) {
                    c.emergencyAt = 0; LockStore.save(this, c); showLockSettings()
                }.apply { background = roundBg(C.CARD, 14, C.LINE) }, lp(top = dp(8)))
            } else {
                col.addView(text("요청하고 30분이 지나면 공부 잠금과 삭제 방지가 모두 꺼져요. 그동안은 그대로 잠겨 있어요.", 13f, C.SUB), lp(top = dp(4)))
                col.addView(bigButton("비상 해제 요청", C.CARD, C.X, 15f) {
                    c.emergencyAt = System.currentTimeMillis(); LockStore.save(this, c); showLockSettings()
                }.apply { background = roundBg(C.CARD, 14, C.X) }, lp(top = dp(8)))
            }
        }
        col.addView(bigButton("뒤로", C.BG, C.SUB, 15f) { inLock = false; showList() }, lp(top = dp(16)))
    }

    private fun launcherApps(): List<Pair<String, String>> {
        val pm = packageManager
        return try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .sortedBy { it.second }
        } catch (e: Exception) { emptyList() }
    }

    private fun appNames(pkgs: Set<String>): List<String> {
        if (pkgs.isEmpty()) return emptyList()
        return launcherApps().filter { it.first in pkgs }.map { it.second }
    }

    private fun pickAllowedApps(c: LockConfig) {
        val sys = LockStore.systemAllowed(this)
        val apps = launcherApps().filter { it.first !in sys }
        val labels = apps.map { it.second }.toTypedArray()
        val checked = apps.map { it.first in c.allowed }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle("잠금 중에도 쓸 앱")
            .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("확인") { _, _ ->
                c.allowed = apps.indices.filter { checked[it] }.map { apps[it].first }.toMutableSet()
                LockStore.save(this, c)
                showLockSettings()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}

package kr.barox.alarm

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * 알람이 울리면 뜨는 OX 화면.
 * - 화면을 누르면 소리가 멈추고 문제가 나옴
 * - idleSec 동안 아무 입력이 없거나 앱을 벗어나면 다시 울림
 * - 한 회차(1/5/10문항)에서 목표 정답 수를 넘겨야 알람이 꺼짐. 못 넘기면 새 문제로 다시
 */
class QuizActivity : Activity() {

    private lateinit var alarm: Alarm
    private var testMode = false
    private var lockMode = false   // 공부 잠금으로 뜬 경우
    private val ui = Handler(Looper.getMainLooper())

    private var started = false
    private var finished = false
    private var muted = false
    private var lastTouch = SystemClock.elapsedRealtime()

    private var roundItems: List<OxItem> = emptyList()
    private var idx = 0
    private var correct = 0
    private var roundNo = 0
    private val usedIds = mutableSetOf<String>()
    private var answered = false
    private var qDeadline = 0L

    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        testMode = intent.getBooleanExtra("test", false)
        lockMode = intent.getBooleanExtra("lock", false)
        val id = intent.getIntExtra("alarmId", -1)
        val json = intent.getStringExtra("alarmJson")
        alarm = if (json != null) Alarm.fromJson(org.json.JSONObject(json)) else AlarmStore.get(this, id) ?: Alarm(id)
        if (!testMode && !lockMode && AlarmService.activeAlarmId < 0) {
            // 이미 꺼진 알람의 알림을 눌러 들어온 경우
            finish(); return
        }

        root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        setContentView(root)
        showStart()
        ui.post(watchdog)
    }

    // ───────── 무입력 감시 ─────────
    private val watchdog = object : Runnable {
        override fun run() {
            if (finished) return
            val idle = (SystemClock.elapsedRealtime() - lastTouch) / 1000
            if (started && !testMode && !lockMode && muted && idle >= alarm.idleSec) {
                // 조는 중: 다시 울림
                setMuted(false)
            }
            updateTimer()
            ui.postDelayed(this, 250)
        }
    }

    private fun setMuted(m: Boolean) {
        if (testMode || lockMode || muted == m) return
        muted = m
        if (m) AlarmService.mute(this) else AlarmService.unmute(this)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            lastTouch = SystemClock.elapsedRealtime()
            if (started) setMuted(true)
        }
        return super.dispatchTouchEvent(ev)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            testMode || finished -> super.onBackPressed()
            // 공부 잠금: 아직 잠금 시간이 아니면(미리 풀기) 그냥 닫고, 잠겨 있으면 뒤로 숨기기만 함
            lockMode -> if (!LockStore.isLocked(LockStore.load(this))) super.onBackPressed() else moveTaskToBack(true)
            // 알람 중에는 뒤로가기 무시
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val newLock = intent.getBooleanExtra("lock", false)
        // 알람 문제를 푸는 중에는 공부 잠금 요청을 무시
        if (!lockMode && !testMode && !finished && newLock) return
        if (finished || newLock != lockMode || intent.getBooleanExtra("test", false) != testMode) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!finished) setMuted(false)   // 홈으로 나가면 다시 울림
    }

    override fun onStop() {
        super.onStop()
        if (!finished) setMuted(false)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ───────── 화면들 ─────────
    private fun page(): LinearLayout {
        root.removeAllViews()
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(20))
        }
        scroll.addView(col)
        root.addView(scroll)
        return col
    }

    private fun showStart() {
        val col = page()
        col.gravity = Gravity.CENTER
        col.addView(text(if (lockMode) "공부 잠금" else alarm.timeText(), if (lockMode) 44f else 64f, C.INK, true).apply { gravity = Gravity.CENTER }, lp())
        val sub = when {
            lockMode -> "문제를 풀어야 다른 앱을 쓸 수 있어요"
            testMode -> "연습 모드"
            else -> "기상 시간이에요"
        }
        col.addView(text(sub, 20f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(4)))
        val rule = "${alarm.count}문항 중 ${alarm.required()}개 이상 맞히면 해제\n" +
            (if (alarm.timeLimitSec > 0) "문항당 ${alarm.timeLimitSec}초 · " else "") +
            alarm.subjects.sortedBy { SUBJECTS.indexOf(it) }.joinToString(" · ")
        col.addView(text(rule, 15f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(24)))
        col.addView(bigButton("화면을 눌러 문제 풀기", C.ACCENT, size = 20f) { startRound() }, lp(top = dp(40)))
        if (!testMode && !lockMode) {
            col.addView(text("문제를 푸는 동안 소리가 멈춰요. ${alarm.idleSec}초 동안 손을 떼면 다시 울려요.", 13f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(16)))
        }
    }

    private fun startRound() {
        started = true
        setMuted(true)
        roundNo++
        idx = 0; correct = 0
        roundItems = QuestionBank.pick(this, alarm.subjects, alarm.count, usedIds)
        usedIds.addAll(roundItems.map { it.id })
        History.add(this, roundItems.map { it.id })
        showQuestion()
    }

    private var timerView: TextView? = null
    private var timerBar: ProgressBar? = null

    private fun showQuestion() {
        answered = false
        val item = roundItems[idx]
        val col = page()

        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("${idx + 1} / ${roundItems.size}", 15f, C.INK, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("정답 $correct · 목표 ${alarm.required()}" + if (roundNo > 1) " · ${roundNo}회차" else "", 14f, C.SUB))
        col.addView(head, lp())

        if (alarm.timeLimitSec > 0) {
            qDeadline = SystemClock.elapsedRealtime() + alarm.timeLimitSec * 1000L
            timerBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = alarm.timeLimitSec * 1000
                progress = max
            }
            col.addView(timerBar, lp(top = dp(8)))
            timerView = text("", 13f, C.SUB)
            col.addView(timerView, lp())
        } else {
            qDeadline = 0; timerBar = null; timerView = null
        }

        val meta = text("${item.subject} · ${item.source()}", 13f, C.SUB)
        col.addView(meta, lp(top = dp(12)))
        if (item.topic.isNotBlank()) col.addView(text(item.topic, 14f, C.ACCENT, true), lp(top = dp(2)))

        if (item.context.isNotBlank()) {
            val ctxCard = card().apply { background = roundBg(0xFFEFEBE3.toInt(), 12) }
            ctxCard.addView(text("사례", 12f, C.SUB, true))
            ctxCard.addView(text(item.context, 14f, C.INK), lp(top = dp(4)))
            col.addView(ctxCard, lp(top = dp(10)))
        }

        val stmt = card()
        stmt.addView(text(item.text, 18f, C.INK))
        col.addView(stmt, lp(top = dp(10)))

        val spacer = View(this)
        col.addView(spacer, lp(h = 0, weight = 1f))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("O", C.O, size = 34f) { answer(true) }, LinearLayout.LayoutParams(0, dp(96), 1f).apply { marginEnd = dp(8) })
        row.addView(bigButton("X", C.X, size = 34f) { answer(false) }, LinearLayout.LayoutParams(0, dp(96), 1f).apply { marginStart = dp(8) })
        col.addView(row, lp(top = dp(20)))
    }

    private fun updateTimer() {
        if (answered || qDeadline == 0L || roundItems.isEmpty()) return
        val left = qDeadline - SystemClock.elapsedRealtime()
        timerBar?.progress = left.coerceAtLeast(0).toInt()
        timerView?.text = "남은 시간 ${(left.coerceAtLeast(0) + 999) / 1000}초"
        if (left <= 0) answer(null)
    }

    /** pick: true=O, false=X, null=시간초과 */
    private fun answer(pick: Boolean?) {
        if (answered) return
        answered = true
        val item = roundItems[idx]
        val ok = pick != null && pick == item.answer
        if (ok) correct++ else WrongNote.add(this, item.id)
        Stats.record(this, item.subject, ok)
        showFeedback(item, ok, pick == null)
    }

    private fun showFeedback(item: OxItem, ok: Boolean, timeout: Boolean) {
        val col = page()
        col.gravity = Gravity.CENTER
        val verdict = when {
            ok -> "정답"
            timeout -> "시간 초과"
            else -> "오답"
        }
        col.addView(text(verdict, 30f, if (ok) C.O else C.X, true).apply { gravity = Gravity.CENTER }, lp())
        col.addView(text("정답: " + if (item.answer) "O" else "X", 44f, if (item.answer) C.O else C.X, true).apply { gravity = Gravity.CENTER }, lp(top = dp(8)))
        val stmt = card()
        stmt.addView(text(item.text, 15f, C.SUB))
        col.addView(stmt, lp(top = dp(16)))
        col.addView(text(item.source(), 12f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(6)))
        col.addView(bigButton("다음", C.ACCENT) { next() }, lp(top = dp(24)))
        val tok = ++fbToken
        ui.postDelayed({ if (tok == fbToken && !isFinishing) next() }, if (ok) 1200L else 2600L)
    }

    private var fbToken = 0
    private fun next() {
        if (!answered || finished) return   // 버튼+자동진행 중복 방지
        fbToken++
        idx++
        val needLeft = alarm.required() - correct
        val left = roundItems.size - idx
        when {
            correct >= alarm.required() -> success()
            needLeft > left || idx >= roundItems.size -> fail()
            else -> showQuestion()
        }
    }

    private fun fail() {
        answered = true
        val col = page()
        col.gravity = Gravity.CENTER
        col.addView(text("목표 미달", 30f, C.X, true).apply { gravity = Gravity.CENTER }, lp())
        col.addView(text("${roundItems.size}문항 중 ${alarm.required()}개를 맞혀야 해요.\n새 문제로 다시 풀어요.", 16f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(10)))
        col.addView(bigButton("다시 풀기", C.ACCENT) { startRound() }, lp(top = dp(28)))
    }

    private fun success() {
        finished = true
        answered = true
        if (lockMode) LockStore.markSolved(this)
        else if (!testMode) AlarmService.stop(this)
        val col = page()
        col.gravity = Gravity.CENTER
        col.addView(text(if (lockMode) "잠금 해제" else "알람 해제", 34f, C.O, true).apply { gravity = Gravity.CENTER }, lp())
        val total = usedIds.size
        col.addView(text("${roundNo}회차 만에 통과했어요. 오늘도 화이팅!", 16f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(10)))
        col.addView(text("이번에 푼 지문 ${total}개 · 틀린 지문은 오답노트에 저장돼요", 13f, C.SUB).apply { gravity = Gravity.CENTER }, lp(top = dp(6)))
        col.addView(bigButton("닫기", C.ACCENT) { finish() }, lp(top = dp(28)))
        root.setBackgroundColor(Color.WHITE)
    }
}

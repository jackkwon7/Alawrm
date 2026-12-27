package kr.barox.alarm

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import java.util.Calendar

/** 공부 잠금 설정 */
data class LockConfig(
    var enabled: Boolean = false,
    var intervalMin: Int = 60,
    var count: Int = 10,
    var targetPct: Int = 80,
    var startHour: Int = 9,
    var endHour: Int = 23,
    var subjects: MutableSet<String> = SUBJECTS.toMutableSet(),
    var allowed: MutableSet<String> = mutableSetOf(),
    var guard: Boolean = false,          // 삭제 방지
    var lastSolved: Long = 0L,
    var emergencyAt: Long = 0L,          // 비상 해제 요청 시각
    var warnedFor: Long = 0L
)

const val APP_LABEL = "변시 OX 알람"

object LockStore {
    private const val PREF = "lock"
    const val EMERGENCY_MS = 30L * 60 * 1000

    fun load(ctx: Context): LockConfig {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return LockConfig(
            enabled = p.getBoolean("enabled", false),
            intervalMin = p.getInt("intervalMin", 60),
            count = p.getInt("count", 10),
            targetPct = p.getInt("targetPct", 80),
            startHour = p.getInt("startHour", 9),
            endHour = p.getInt("endHour", 23),
            subjects = p.getStringSet("subjects", null)?.toMutableSet() ?: SUBJECTS.toMutableSet(),
            allowed = p.getStringSet("allowed", null)?.toMutableSet() ?: mutableSetOf(),
            guard = p.getBoolean("guard", false),
            lastSolved = p.getLong("lastSolved", 0L),
            emergencyAt = p.getLong("emergencyAt", 0L),
            warnedFor = p.getLong("warnedFor", 0L)
        )
    }

    fun save(ctx: Context, c: LockConfig) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", c.enabled)
            .putInt("intervalMin", c.intervalMin)
            .putInt("count", c.count)
            .putInt("targetPct", c.targetPct)
            .putInt("startHour", c.startHour)
            .putInt("endHour", c.endHour)
            .putStringSet("subjects", HashSet(c.subjects))
            .putStringSet("allowed", HashSet(c.allowed))
            .putBoolean("guard", c.guard)
            .putLong("lastSolved", c.lastSolved)
            .putLong("emergencyAt", c.emergencyAt)
            .putLong("warnedFor", c.warnedFor)
            .apply()
    }

    /** 비상 해제 대기(30분)가 끝났으면 잠금·삭제 방지를 모두 끔. 바뀌었으면 true */
    fun applyEmergency(ctx: Context, c: LockConfig): Boolean {
        if (c.emergencyAt > 0 && System.currentTimeMillis() - c.emergencyAt >= EMERGENCY_MS) {
            c.enabled = false
            c.guard = false
            c.emergencyAt = 0
            save(ctx, c)
            try {
                val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                if (dpm.isAdminActive(adminComponent(ctx))) dpm.removeActiveAdmin(adminComponent(ctx))
            } catch (e: Exception) { }
            return true
        }
        return false
    }

    fun inWindow(c: LockConfig, now: Long): Boolean {
        val h = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return when {
            c.startHour == c.endHour -> true
            c.startHour < c.endHour -> h >= c.startHour && h < c.endHour
            else -> h >= c.startHour || h < c.endHour
        }
    }

    /** 오늘 작동이 시작된 시각 (시작 시각부터 주기를 셈) */
    private fun windowStart(c: LockConfig, now: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, c.startHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis > now) cal.add(Calendar.DAY_OF_YEAR, -1)
        return cal.timeInMillis
    }

    fun dueAt(c: LockConfig, now: Long = System.currentTimeMillis()): Long =
        maxOf(c.lastSolved, windowStart(c, now)) + c.intervalMin * 60_000L

    fun isLocked(c: LockConfig, now: Long = System.currentTimeMillis()): Boolean =
        c.enabled && inWindow(c, now) && now >= dueAt(c, now)

    fun markSolved(ctx: Context) {
        val c = load(ctx)
        c.lastSolved = System.currentTimeMillis()
        save(ctx, c)
    }

    fun asAlarm(c: LockConfig): Alarm =
        Alarm(id = -77, count = c.count, targetPct = c.targetPct, timeLimitSec = 0, subjects = c.subjects.toMutableSet())

    /** 잠금 중에도 항상 쓸 수 있는 것: 이 앱, 전화·긴급전화, 문자, 홈 화면, 키보드, 시스템 화면 */
    fun systemAllowed(ctx: Context): Set<String> {
        val s = mutableSetOf(
            ctx.packageName, "android", "com.android.systemui",
            "com.android.phone", "com.android.server.telecom", "com.android.incallui",
            "com.samsung.android.incallui", "com.google.android.dialer", "com.samsung.android.dialer",
            "com.android.dialer", "com.android.emergency", "com.samsung.android.emergency"
        )
        val pm = ctx.packageManager
        try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                .forEach { s.add(it.activityInfo.packageName) }
            pm.queryIntentActivities(Intent(Intent.ACTION_DIAL), 0)
                .forEach { s.add(it.activityInfo.packageName) }
        } catch (e: Exception) { }
        try { Telephony.Sms.getDefaultSmsPackage(ctx)?.let { s.add(it) } } catch (e: Exception) { }
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.enabledInputMethodList.forEach { s.add(it.packageName) }
        } catch (e: Exception) { }
        return s
    }
}

fun adminComponent(ctx: Context): ComponentName = ComponentName(ctx, AdminReceiver::class.java)

fun isAdminActive(ctx: Context): Boolean =
    (ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(adminComponent(ctx))

/** 기기 관리자: 활성화되어 있으면 삭제 전에 관리자 해제부터 해야 함 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "삭제 방지가 풀려요. 앱의 공부 잠금 화면에서 비상 해제를 이용해 주세요."
}

/**
 * 접근성 서비스: 지금 화면에 뜬 앱을 보고
 * - 잠금 시간이면 허용되지 않은 앱 대신 OX 화면을 띄움
 * - 삭제 방지가 켜져 있으면 이 앱의 삭제·권한 해제 화면을 닫음
 */
class LockService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var allowCache: Set<String> = emptySet()
    private var allowAt = 0L
    private var lastLaunch = 0L
    private var lastGuardCheck = 0L

    private val ticker = object : Runnable {
        override fun run() {
            try { tick() } catch (e: Exception) { }
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        handler.post(ticker)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    private fun allowed(c: LockConfig): Set<String> {
        val now = System.currentTimeMillis()
        if (now - allowAt > 60_000) {
            allowCache = LockStore.systemAllowed(this)
            allowAt = now
        }
        return allowCache + c.allowed
    }

    private fun isGuardTarget(pkg: String): Boolean =
        pkg.contains("settings") || pkg.contains("packageinstaller") || pkg.contains("permissioncontroller") || pkg.contains("accessibility")

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val ev = e ?: return
        val pkg = ev.packageName?.toString() ?: return
        val stateChanged = ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val guardTarget = isGuardTarget(pkg)
        if (!stateChanged && !guardTarget) return

        val c = LockStore.load(this)
        LockStore.applyEmergency(this, c)

        if (c.guard && guardTarget) {
            val now = System.currentTimeMillis()
            if (stateChanged || now - lastGuardCheck > 700) {
                lastGuardCheck = now
                if (looksLikeRemoval()) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    Toast.makeText(this, "삭제 방지 중이에요. 끄려면 앱에서 비상 해제를 이용해 주세요.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        if (!stateChanged) return
        if (AlarmService.activeAlarmId >= 0) return   // 알람이 울리는 중이면 알람 화면 우선
        if (!LockStore.isLocked(c)) return
        if (pkg in allowed(c)) return
        openQuiz(c)
    }

    private val removeWords = listOf(
        "삭제", "제거", "강제 중지", "사용 중지", "비활성화", "관리자", "접근성",
        "Uninstall", "Deactivate", "Force stop", "Disable", "Accessibility"
    )

    /** 지금 화면에 이 앱 이름과 삭제·해제 관련 단어가 함께 보이면 true */
    private fun looksLikeRemoval(): Boolean {
        val root = rootInActiveWindow ?: return false
        val sb = StringBuilder()
        collect(root, sb, intArrayOf(0))
        val t = sb.toString()
        if (!t.contains(APP_LABEL)) return false
        return removeWords.any { t.contains(it) }
    }

    private fun collect(n: AccessibilityNodeInfo?, sb: StringBuilder, cnt: IntArray) {
        if (n == null || cnt[0] > 400) return
        cnt[0]++
        n.text?.let { sb.append(it).append('\n') }
        n.contentDescription?.let { sb.append(it).append('\n') }
        for (i in 0 until n.childCount) collect(n.getChild(i), sb, cnt)
    }

    private fun openQuiz(c: LockConfig) {
        val now = System.currentTimeMillis()
        if (now - lastLaunch < 800) return
        lastLaunch = now
        try {
            startActivity(
                Intent(this, QuizActivity::class.java)
                    .putExtra("lock", true)
                    .putExtra("alarmJson", LockStore.asAlarm(c).toJson().toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) { }
    }

    /** 30초마다: 잠금 5분 전 알림, 잠금 시각이 되면 보고 있던 앱 위로 문제 화면 */
    private fun tick() {
        val c = LockStore.load(this)
        if (LockStore.applyEmergency(this, c)) return
        val now = System.currentTimeMillis()
        if (!c.enabled || !LockStore.inWindow(c, now)) return
        val due = LockStore.dueAt(c, now)
        val left = due - now
        if (left > 0 && left <= 5 * 60_000L && c.warnedFor != due) {
            c.warnedFor = due
            LockStore.save(this, c)
            notifyWarn((left / 60_000L) + 1)
        }
        if (left <= 0 && AlarmService.activeAlarmId < 0) {
            val pkg = rootInActiveWindow?.packageName?.toString()
            if (pkg != null && pkg !in allowed(c)) openQuiz(c)
        }
    }

    private fun notifyWarn(minutes: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel("lock_warn") == null) {
            nm.createNotificationChannel(NotificationChannel("lock_warn", "공부 잠금 예고", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val pi = PendingIntent.getActivity(
            this, 2,
            Intent(this, QuizActivity::class.java)
                .putExtra("lock", true)
                .putExtra("alarmJson", LockStore.asAlarm(LockStore.load(this)).toJson().toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "lock_warn")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("${minutes}분 뒤 공부 잠금")
            .setContentText("지금 미리 풀면 잠기지 않아요")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try { nm.notify(7101, n) } catch (e: Exception) { }
    }
}

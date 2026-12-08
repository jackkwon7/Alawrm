package kr.barox.alarm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

val SUBJECTS = listOf("헌법", "행정법", "민법", "상법", "민사소송법", "형법", "형사소송법")
val GROUPS = linkedMapOf(
    "공법" to listOf("헌법", "행정법"),
    "민사" to listOf("민법", "상법", "민사소송법"),
    "형사" to listOf("형법", "형사소송법")
)
val DAY_NAMES = listOf("월", "화", "수", "목", "금", "토", "일")

/** 알람 하나의 설정 */
data class Alarm(
    var id: Int,
    var hour: Int = 7,
    var minute: Int = 0,
    var days: Int = 0,               // 비트마스크: bit0=월 … bit6=일, 0이면 1회
    var subjects: MutableSet<String> = SUBJECTS.toMutableSet(),
    var count: Int = 5,              // 1 / 5 / 10
    var targetPct: Int = 80,         // 목표 정답률
    var timeLimitSec: Int = 20,      // 문항당 제한시간, 0 = 없음
    var volumePct: Int = 100,        // 100~150
    var idleSec: Int = 30,           // 무입력 시 다시 울리기까지
    var enabled: Boolean = true
) {
    /** 회차를 통과하는 데 필요한 정답 수 */
    fun required(): Int {
        if (count <= 1) return 1
        return Math.ceil(count * targetPct / 100.0).toInt().coerceIn(1, count)
    }

    fun timeText(): String = String.format("%02d:%02d", hour, minute)

    fun daysText(): String {
        if (days == 0) return "1회"
        if (days == 0b1111111) return "매일"
        if (days == 0b0011111) return "평일"
        return DAY_NAMES.indices.filter { days and (1 shl it) != 0 }.joinToString(" ") { DAY_NAMES[it] }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("hour", hour); put("minute", minute); put("days", days)
        put("subjects", JSONArray(subjects.toList()))
        put("count", count); put("targetPct", targetPct); put("timeLimitSec", timeLimitSec)
        put("volumePct", volumePct); put("idleSec", idleSec); put("enabled", enabled)
    }

    companion object {
        fun fromJson(o: JSONObject): Alarm {
            val subs = mutableSetOf<String>()
            val arr = o.optJSONArray("subjects") ?: JSONArray()
            for (i in 0 until arr.length()) subs.add(arr.getString(i))
            return Alarm(
                id = o.getInt("id"),
                hour = o.optInt("hour", 7),
                minute = o.optInt("minute", 0),
                days = o.optInt("days", 0),
                subjects = if (subs.isEmpty()) SUBJECTS.toMutableSet() else subs,
                count = o.optInt("count", 5),
                targetPct = o.optInt("targetPct", 80),
                timeLimitSec = o.optInt("timeLimitSec", 20),
                volumePct = o.optInt("volumePct", 100),
                idleSec = o.optInt("idleSec", 30),
                enabled = o.optBoolean("enabled", true)
            )
        }
    }
}

object AlarmStore {
    private const val PREF = "alarms"

    fun load(ctx: Context): MutableList<Alarm> {
        val s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("list", "[]") ?: "[]"
        val arr = JSONArray(s)
        val out = mutableListOf<Alarm>()
        for (i in 0 until arr.length()) out.add(Alarm.fromJson(arr.getJSONObject(i)))
        out.sortWith(compareBy({ it.hour }, { it.minute }))
        return out
    }

    fun saveAll(ctx: Context, list: List<Alarm>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("list", arr.toString()).apply()
    }

    fun get(ctx: Context, id: Int): Alarm? = load(ctx).firstOrNull { it.id == id }

    fun upsert(ctx: Context, a: Alarm) {
        val list = load(ctx)
        val i = list.indexOfFirst { it.id == a.id }
        if (i >= 0) list[i] = a else list.add(a)
        saveAll(ctx, list)
    }

    fun delete(ctx: Context, id: Int) {
        saveAll(ctx, load(ctx).filter { it.id != id })
    }

    fun newId(ctx: Context): Int = (load(ctx).maxOfOrNull { it.id } ?: 0) + 1
}

/** OX 지문 하나 */
data class OxItem(
    val id: String,
    val subject: String,
    val label: String,
    val text: String,
    val answer: Boolean,
    val round: Int,
    val group: String,
    val qno: Int,
    val topic: String,
    val context: String
) {
    fun source(): String = "제${round}회 ${group} 문${qno} $label"
}

object QuestionBank {
    @Volatile private var cache: List<OxItem>? = null

    fun all(ctx: Context): List<OxItem> {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val txt = ctx.assets.open("ox.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(txt)
            val qs = root.getJSONArray("questions")
            val items = root.getJSONArray("items")
            val out = ArrayList<OxItem>(items.length())
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val q = qs.getJSONObject(o.getInt("q"))
                out.add(
                    OxItem(
                        id = o.getString("id"),
                        subject = o.getString("sub"),
                        label = o.getString("l"),
                        text = o.getString("x"),
                        answer = o.getBoolean("a"),
                        round = q.getInt("r"),
                        group = q.getString("g"),
                        qno = q.getInt("n"),
                        topic = q.optString("t", ""),
                        context = q.optString("c", "")
                    )
                )
            }
            cache = out
            return out
        }
    }

    fun countBySubject(ctx: Context): Map<String, Int> = all(ctx).groupingBy { it.subject }.eachCount()

    /** 과목 안에서 무작위로 n개. 최근에 낸 지문은 되도록 피하고, 틀렸던 지문은 조금 더 자주 냄 */
    fun pick(ctx: Context, subjects: Set<String>, n: Int, exclude: Set<String>): List<OxItem> {
        val pool = all(ctx).filter { it.subject in subjects && it.id !in exclude }
        val base = if (pool.size >= n) pool else all(ctx).filter { it.subject in subjects }
        val recent = History.recent(ctx)
        val wrong = WrongNote.counts(ctx)
        val fresh = base.filter { it.id !in recent }
        val src = if (fresh.size >= n) fresh else base
        // 가중 무작위: 틀린 횟수만큼 가중치 추가
        val weighted = src.map { it to (1.0 + 1.5 * (wrong[it.id] ?: 0)) * Math.random() }
        return weighted.sortedByDescending { it.second }.take(n).map { it.first }
    }
}

/** 최근 출제 기록 (같은 지문 반복 방지) */
object History {
    private const val PREF = "history"
    private const val KEEP = 600

    fun recent(ctx: Context): Set<String> {
        val s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("ids", "") ?: ""
        return if (s.isEmpty()) emptySet() else s.split("|").toSet()
    }

    fun add(ctx: Context, ids: List<String>) {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val cur = (p.getString("ids", "") ?: "").split("|").filter { it.isNotEmpty() }.toMutableList()
        cur.addAll(ids)
        val trimmed = if (cur.size > KEEP) cur.subList(cur.size - KEEP, cur.size) else cur
        p.edit().putString("ids", trimmed.joinToString("|")).apply()
    }
}

/** 오답노트: 지문 id → 틀린 횟수 */
object WrongNote {
    private const val PREF = "wrong"

    fun counts(ctx: Context): Map<String, Int> {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return p.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
    }

    fun add(ctx: Context, id: String) {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        p.edit().putInt(id, p.getInt(id, 0) + 1).apply()
    }

    fun remove(ctx: Context, id: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(id).apply()
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

/** 누적 통계 */
object Stats {
    private const val PREF = "stats"

    fun record(ctx: Context, subject: String, correct: Boolean) {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        p.edit()
            .putInt("t_$subject", p.getInt("t_$subject", 0) + 1)
            .putInt("c_$subject", p.getInt("c_$subject", 0) + if (correct) 1 else 0)
            .apply()
    }

    fun summary(ctx: Context): List<Triple<String, Int, Int>> {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return SUBJECTS.map { Triple(it, p.getInt("c_$it", 0), p.getInt("t_$it", 0)) }
    }
}

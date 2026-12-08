package kr.barox.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object Scheduler {

    /** 다음 울릴 시각(밀리초). 꺼져 있으면 null */
    fun nextTrigger(a: Alarm, now: Long = System.currentTimeMillis()): Long? {
        if (!a.enabled) return null
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, a.hour)
            set(Calendar.MINUTE, a.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        for (i in 0..7) {
            if (cal.timeInMillis > now) {
                if (a.days == 0) return cal.timeInMillis
                // Calendar: 일=1 … 토=7  →  우리 비트: 월=0 … 일=6
                val bit = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
                if (a.days and (1 shl bit) != 0) return cal.timeInMillis
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    private fun pending(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).putExtra("alarmId", id)
        return PendingIntent.getBroadcast(
            ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun schedule(ctx: Context, a: Alarm) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val t = nextTrigger(a)
        if (t == null) {
            am.cancel(pending(ctx, a.id)); return
        }
        val show = PendingIntent.getActivity(
            ctx, 10000 + a.id, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(t, show), pending(ctx, a.id))
    }

    fun cancel(ctx: Context, id: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(ctx, id))
    }

    fun rescheduleAll(ctx: Context) {
        AlarmStore.load(ctx).forEach { schedule(ctx, it) }
    }

    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra("alarmId", -1)
        val a = AlarmStore.get(ctx, id) ?: return
        // 1회 알람이면 끄고, 반복 알람이면 다음 회차 예약
        if (a.days == 0) {
            a.enabled = false
            AlarmStore.upsert(ctx, a)
        } else {
            Scheduler.schedule(ctx, a)
        }
        AlarmService.start(ctx, id)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Scheduler.rescheduleAll(ctx)
    }
}

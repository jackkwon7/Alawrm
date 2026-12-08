package kr.barox.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/**
 * 알람 소리를 울리는 포그라운드 서비스.
 * 소리는 녹음 음원이 아니라 코드로 합성한 비프음이라 저작권 문제가 없음.
 */
class AlarmService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_MUTE = "mute"
        const val ACTION_UNMUTE = "unmute"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "alarm_ringing"
        private const val NOTI_ID = 7001
        private const val MAX_RING_MS = 60L * 60 * 1000   // 안전장치: 최대 1시간

        @Volatile var activeAlarmId: Int = -1
            private set

        fun start(ctx: Context, alarmId: Int) {
            val i = Intent(ctx, AlarmService::class.java).setAction(ACTION_START).putExtra("alarmId", alarmId)
            ctx.startForegroundService(i)
        }

        private fun send(ctx: Context, action: String) {
            if (activeAlarmId < 0) return
            ctx.startService(Intent(ctx, AlarmService::class.java).setAction(action))
        }

        fun mute(ctx: Context) = send(ctx, ACTION_MUTE)
        fun unmute(ctx: Context) = send(ctx, ACTION_UNMUTE)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP)
    }

    private var track: AudioTrack? = null
    private var enhancer: LoudnessEnhancer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var prevAlarmVolume = -1
    private val handler = Handler(Looper.getMainLooper())
    private val safetyStop = Runnable { stopEverything() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getIntExtra("alarmId", -1)
                startForegroundNow(id)
                if (activeAlarmId < 0) {
                    activeAlarmId = id
                    val alarm = AlarmStore.get(this, id) ?: Alarm(id)
                    startRinging(alarm)
                    openQuiz(id)
                }
            }
            ACTION_MUTE -> pauseSound()
            ACTION_UNMUTE -> resumeSound()
            ACTION_STOP -> stopEverything()
            else -> {
                // 시스템이 서비스를 재시작한 경우: 알람이 남아 있으면 계속 울림
                if (activeAlarmId < 0) stopSelf()
            }
        }
        return START_STICKY
    }

    private fun quizIntent(id: Int): PendingIntent {
        val i = Intent(this, QuizActivity::class.java)
            .putExtra("alarmId", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun startForegroundNow(id: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            val ch = NotificationChannel(CHANNEL, "알람 울림", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
        val pi = quizIntent(if (activeAlarmId >= 0) activeAlarmId else id)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("변시 OX 알람")
            .setContentText("OX 문제를 풀어야 알람이 꺼져요")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTI_ID, n)
        }
    }

    private fun openQuiz(id: Int) {
        try {
            startActivity(
                Intent(this, QuizActivity::class.java)
                    .putExtra("alarmId", id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            // 백그라운드 실행 제한 시에는 전체화면 알림이 대신 화면을 띄움
        }
    }

    /** 2음 비프 × 3회 + 쉼 = 약 1.3초짜리 패턴을 무한 반복 */
    private fun buildPattern(sampleRate: Int): ShortArray {
        val beepMs = 140; val gapMs = 70; val restMs = 520
        val total = (3 * (beepMs + gapMs) + restMs) * sampleRate / 1000
        val buf = ShortArray(total)
        var pos = 0
        repeat(3) {
            val n = beepMs * sampleRate / 1000
            for (i in 0 until n) {
                val t = i.toDouble() / sampleRate
                // 5ms 페이드로 '틱' 잡음 방지
                val env = min(1.0, min(i, n - i) / (0.005 * sampleRate))
                val v = 0.5 * sin(2 * PI * 880.0 * t) + 0.45 * sin(2 * PI * 1320.0 * t)
                buf[pos + i] = (v * env * 0.95 * Short.MAX_VALUE).toInt().toShort()
            }
            pos += n + gapMs * sampleRate / 1000
        }
        return buf
    }

    private fun startRinging(a: Alarm) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "barox:ring").apply { acquire(MAX_RING_MS) }

        // 알람 볼륨을 최대로 (끝나면 원래대로)
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            prevAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) { prevAlarmVolume = -1 }

        val rate = 44100
        val pcm = buildPattern(rate)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        t.write(pcm, 0, pcm.size)
        t.setLoopPoints(0, pcm.size, -1)
        t.setVolume(1.0f)

        // 100% 초과분은 LoudnessEnhancer로 증폭 (150% ≈ +3.5dB)
        if (a.volumePct > 100) {
            try {
                val mB = (2000 * log10(a.volumePct / 100.0)).toInt()
                enhancer = LoudnessEnhancer(t.audioSessionId).apply {
                    setTargetGain(mB)
                    setEnabled(true)
                }
            } catch (e: Exception) { enhancer = null }
        }
        t.play()
        track = t

        startVibration()
        handler.postDelayed(safetyStop, MAX_RING_MS)
    }

    @Suppress("DEPRECATION")
    private fun startVibration() {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        vibrator = v
        try {
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0))
        } catch (e: Exception) { }
    }

    private fun pauseSound() {
        try { track?.pause() } catch (e: Exception) { }
        try { vibrator?.cancel() } catch (e: Exception) { }
    }

    private fun resumeSound() {
        try { track?.play() } catch (e: Exception) { }
        startVibration()
    }

    private fun stopEverything() {
        handler.removeCallbacks(safetyStop)
        try { track?.stop() } catch (e: Exception) { }
        try { track?.release() } catch (e: Exception) { }
        track = null
        try { enhancer?.release() } catch (e: Exception) { }
        enhancer = null
        try { vibrator?.cancel() } catch (e: Exception) { }
        if (prevAlarmVolume >= 0) {
            try {
                (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                    .setStreamVolume(AudioManager.STREAM_ALARM, prevAlarmVolume, 0)
            } catch (e: Exception) { }
            prevAlarmVolume = -1
        }
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { }
        activeAlarmId = -1
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (track != null) stopEverything()
        super.onDestroy()
    }
}

package com.whisperbubble.app

import android.Manifest
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Shows the floating mic bubble and runs the whole dictation flow.
 *
 * - Idle: a small translucent circle. By default it only appears while a text field is focused.
 * - Tap: it stretches into a bar: [X cancel] [live waveform] [pause] [done].
 * - Done: sends the recording to Groq, then types the result into the focused field.
 *
 * Runs as a foreground service (type: microphone) so Android lets it keep
 * recording while other apps are on screen.
 */
class BubbleService : Service() {

    companion object {
        const val ACTION_STOP = "com.whisperbubble.app.STOP"

        /** True while the service is up. Read by MainActivity to label its button. */
        @Volatile
        var running = false
            private set

        /** The live service, so the accessibility service can tell it about focus changes. */
        @Volatile
        var instance: BubbleService? = null
            private set

        private const val CHANNEL_ID = "bubble_service"
        private const val NOTIF_ID = 1

        private const val MAX_DURATION_MS = 10 * 60 * 1000
        private const val MIN_DURATION_MS = 600L

        private const val FADE_MS = 150L
        private const val HIDE_DELAY_MS = 1000L
        private const val WAVE_INTERVAL_MS = 70L

        // Below this peak the recording is treated as silence. Whisper tends to
        // invent text ("Thank you.") when it is fed silence.
        private const val SPEECH_PEAK_THRESHOLD = 1000

        private val COLOR_IDLE = 0xFF4F46E5.toInt()
        private val COLOR_PROCESSING = 0xFFD97706.toInt()
        private val COLOR_BAR = 0xFF1F2937.toInt()
        private val COLOR_DONE = 0xFF16A34A.toInt()
        private const val COLOR_BUTTON = 0x33FFFFFF
    }

    private enum class State { IDLE, RECORDING, PAUSED, PROCESSING }

    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var rootView: FrameLayout? = null
    private var circleView: FrameLayout? = null
    private var circleBackground: GradientDrawable? = null
    private var circleIcon: ImageView? = null
    private var barView: LinearLayout? = null
    private var waveform: WaveformView? = null
    private var pauseButton: ImageView? = null
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var attached = false       // is the bubble window currently added to the screen?
    private var barMode = false        // is the window currently the wide recording bar?
    private var typingFocused = false  // does a text field have focus right now?

    private var state = State.IDLE
    private var recorder: MediaRecorder? = null
    private var audioFile: File? = null
    private var activeMs = 0L          // recorded time before the current segment (pauses excluded)
    private var segmentStartedAt = 0L
    private var peakAmplitude = 0
    private var transcribeJob: Job? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_OPACITY || key == Prefs.KEY_SHOW_MODE) updateVisibility()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val channel = NotificationChannel(
            CHANNEL_ID, "Floating bubble", NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        Prefs.registerListener(this, prefListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            toast("Couldn't start the bubble: ${e.message}", long = true)
            stopSelf()
            return START_NOT_STICKY
        }

        if (rootView == null) {
            if (!Settings.canDrawOverlays(this)) {
                toast("Allow “Display over other apps” first.", long = true)
                stopSelf()
                return START_NOT_STICKY
            }
            buildViews()
        }
        running = true
        updateVisibility()
        TextInsertService.instance?.refreshFocusState()
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (rootView != null) {
            clampPosition()
            updateLayoutSafe()
        }
    }

    override fun onDestroy() {
        running = false
        instance = null
        Prefs.unregisterListener(this, prefListener)
        handler.removeCallbacksAndMessages(null)
        transcribeJob?.cancel()
        scope.cancel()
        try {
            recorder?.stop()
        } catch (e: Exception) {
            // Nothing recorded yet; ignore.
        }
        releaseRecorder()
        audioFile?.delete()
        rootView?.animate()?.cancel()
        detachNow()
        rootView = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- called by the accessibility service

    /** A text field gained or lost focus. */
    fun onTypingFocusChanged(focused: Boolean) {
        typingFocused = focused
        updateVisibility()
    }

    /** The accessibility service connected or disconnected, which changes whether we can detect fields. */
    fun refreshVisibility() {
        updateVisibility()
    }

    // ---------------------------------------------------------------- building the bubble

    private fun buildViews() {
        val circleSize = dp(56)

        // Idle / processing: a round bubble.
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_IDLE)
        }
        val icon = ImageView(this).apply { setImageResource(R.drawable.ic_mic) }
        val circle = FrameLayout(this).apply {
            background = bg
            addView(icon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }

        // Recording / paused: a dark pill with  [X] [waveform] [pause] [done].
        val wave = WaveformView(this)
        val cancelButton = iconButton(R.drawable.ic_close, COLOR_BUTTON, "Cancel recording") {
            cancelRecording()
        }
        val pause = iconButton(R.drawable.ic_pause, COLOR_BUTTON, "Pause or resume") {
            togglePause()
        }
        val doneButton = iconButton(R.drawable.ic_check, COLOR_DONE, "Finish and transcribe") {
            stopRecordingAndTranscribe()
        }
        val pillBackground = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(COLOR_BAR)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
            background = pillBackground
            visibility = View.GONE
            addView(cancelButton, LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(
                wave,
                LinearLayout.LayoutParams(dp(104), dp(28)).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            )
            addView(pause, LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(
                doneButton,
                LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(6) }
            )
        }

        val root = FrameLayout(this).apply {
            addView(
                circle,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                bar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            contentDescription = "Dictation bubble"
            setOnClickListener { onBubbleTapped() }
        }

        circleBackground = bg
        circleIcon = icon
        circleView = circle
        barView = bar
        waveform = wave
        pauseButton = pause
        rootView = root
        barMode = false

        layoutParams = WindowManager.LayoutParams(
            circleSize,
            circleSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NOT_FOCUSABLE keeps the text field you're typing in focused while you tap the bubble.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val (screenW, screenH) = screenSize()
            val savedX = Prefs.bubbleX(this@BubbleService)
            val savedY = Prefs.bubbleY(this@BubbleService)
            x = if (savedX >= 0) savedX else screenW - circleSize - dp(4)
            y = if (savedY >= 0) savedY else screenH / 2
        }
        clampPosition()
        attachDragHandling(root)
    }

    private fun iconButton(
        iconRes: Int,
        backgroundColor: Int,
        description: String,
        onClick: () -> Unit
    ): ImageView {
        val button = ImageView(this)
        button.setImageResource(iconRes)
        button.setPadding(dp(8), dp(8), dp(8), dp(8))
        button.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(backgroundColor)
        }
        button.contentDescription = description
        button.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
        return button
    }

    // ---------------------------------------------------------------- showing, hiding, dragging

    private fun wantVisible(): Boolean = when {
        state != State.IDLE -> true
        Prefs.showMode(this) == Prefs.SHOW_ALWAYS -> true
        // Without the accessibility service we can't tell when you're typing,
        // so stay visible rather than never appearing.
        TextInsertService.instance == null -> true
        else -> typingFocused
    }

    private fun targetAlpha(): Float =
        if (state == State.IDLE) Prefs.opacity(this) / 100f else 1f

    private val hideRunnable = Runnable {
        val root = rootView
        if (root != null && attached && !wantVisible()) {
            root.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
                if (!wantVisible()) detachNow()
            }.start()
        }
    }

    private fun updateVisibility() {
        val root = rootView ?: return
        if (wantVisible()) {
            handler.removeCallbacks(hideRunnable)
            if (!attached) {
                try {
                    root.alpha = 0f
                    windowManager.addView(root, layoutParams)
                    attached = true
                } catch (e: Exception) {
                    toast("Couldn't show the bubble: ${e.message}", long = true)
                    stopSelf()
                    return
                }
            }
            root.animate().alpha(targetAlpha()).setDuration(FADE_MS).start()
        } else if (attached) {
            // Linger for a second so the bubble doesn't flicker while you move between fields.
            handler.removeCallbacks(hideRunnable)
            handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
        }
    }

    private fun detachNow() {
        val root = rootView ?: return
        if (attached) {
            try {
                windowManager.removeView(root)
            } catch (e: IllegalArgumentException) {
                // Already removed.
            }
            attached = false
        }
    }

    private fun attachDragHandling(view: View) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        layoutParams.x = startX + dx.toInt()
                        layoutParams.y = startY + dy.toInt()
                        clampPosition()
                        updateLayoutSafe()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) finishDrag() else v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) finishDrag()
                    true
                }
                else -> false
            }
        }
    }

    /** After dragging the idle circle, glide it to the nearest screen edge and remember where it is. */
    private fun finishDrag() {
        if (barMode) return // the recording bar just stays where you put it
        val (screenW, _) = screenSize()
        val margin = dp(4)
        val width = layoutParams.width
        val target = if (layoutParams.x + width / 2 < screenW / 2) margin else screenW - width - margin
        Prefs.setBubblePosition(this, target, layoutParams.y)
        ValueAnimator.ofInt(layoutParams.x, target).apply {
            duration = 180
            addUpdateListener {
                layoutParams.x = it.animatedValue as Int
                updateLayoutSafe()
            }
            start()
        }
    }

    private fun clampPosition() {
        val (screenW, screenH) = screenSize()
        layoutParams.x = layoutParams.x.coerceIn(0, (screenW - layoutParams.width).coerceAtLeast(0))
        layoutParams.y = layoutParams.y.coerceIn(0, (screenH - layoutParams.height).coerceAtLeast(0))
    }

    private fun updateLayoutSafe() {
        val root = rootView ?: return
        if (!attached) return
        try {
            windowManager.updateViewLayout(root, layoutParams)
        } catch (e: IllegalArgumentException) {
            // View was removed while we were updating it.
        }
    }

    /** Swaps the window between the small circle and the wide recording bar, growing toward screen centre. */
    private fun switchMode(toBar: Boolean) {
        val (screenW, _) = screenSize()
        val circleSize = dp(56)
        val barW = dp(246)
        val barH = dp(48)
        if (toBar) {
            val rightSide = layoutParams.x + circleSize / 2 > screenW / 2
            if (rightSide) layoutParams.x = layoutParams.x + circleSize - barW
            layoutParams.y = layoutParams.y + (circleSize - barH) / 2
            layoutParams.width = barW
            layoutParams.height = barH
        } else {
            val rightSide = layoutParams.x + barW / 2 > screenW / 2
            if (rightSide) layoutParams.x = layoutParams.x + barW - circleSize
            layoutParams.y = layoutParams.y - (circleSize - barH) / 2
            layoutParams.width = circleSize
            layoutParams.height = circleSize
        }
        barMode = toBar
        circleView?.visibility = if (toBar) View.GONE else View.VISIBLE
        barView?.visibility = if (toBar) View.VISIBLE else View.GONE
        clampPosition()
        if (!toBar) Prefs.setBubblePosition(this, layoutParams.x, layoutParams.y)
        updateLayoutSafe()
    }

    /** Brings the bubble's look in line with the current state. */
    private fun updateUi() {
        val wantBar = state == State.RECORDING || state == State.PAUSED
        if (wantBar != barMode) switchMode(wantBar)
        val processing = state == State.PROCESSING
        circleBackground?.setColor(if (processing) COLOR_PROCESSING else COLOR_IDLE)
        circleIcon?.setImageResource(if (processing) R.drawable.ic_more else R.drawable.ic_mic)
        pauseButton?.setImageResource(if (state == State.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)
        waveform?.dimmed = state == State.PAUSED
        updateVisibility()
    }

    // ---------------------------------------------------------------- dictation flow

    private fun onBubbleTapped() {
        // Only the idle circle starts a recording. While the bar is up, use its buttons.
        if (state == State.IDLE) {
            rootView?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            startRecording()
        }
    }

    private fun startRecording() {
        if (Prefs.apiKey(this).isBlank()) {
            toast("Add your Groq API key in the app first.", long = true)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            toast("Microphone permission is missing. Open the app to allow it.", long = true)
            return
        }

        val file = File(cacheDir, "recording.m4a")
        try {
            val r = createRecorder()
            recorder = r
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16000)
            r.setAudioEncodingBitRate(64000)
            r.setMaxDuration(MAX_DURATION_MS)
            r.setOutputFile(file.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    stopRecordingAndTranscribe()
                }
            }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            releaseRecorder()
            toast("Couldn't start recording. Is another app using the mic?", long = true)
            return
        }

        audioFile = file
        peakAmplitude = 0
        activeMs = 0L
        segmentStartedAt = SystemClock.elapsedRealtime()
        waveform?.reset()
        state = State.RECORDING
        updateUi()
        handler.post(waveRunnable)
    }

    /** Samples the mic level while recording: feeds the waveform and detects silence. */
    private val waveRunnable = object : Runnable {
        override fun run() {
            if (state != State.RECORDING) return
            val amp = try {
                recorder?.maxAmplitude ?: 0
            } catch (e: Exception) {
                0
            }
            if (amp > peakAmplitude) peakAmplitude = amp
            waveform?.push(sqrt((amp / 9000f).coerceIn(0f, 1f)))
            handler.postDelayed(this, WAVE_INTERVAL_MS)
        }
    }

    private fun togglePause() {
        when (state) {
            State.RECORDING -> pauseRecording()
            State.PAUSED -> resumeRecording()
            else -> Unit
        }
    }

    /** Stops capturing but keeps everything recorded so far. */
    private fun pauseRecording() {
        try {
            recorder?.pause()
        } catch (e: Exception) {
            toast("Couldn't pause the recording.")
            return
        }
        handler.removeCallbacks(waveRunnable)
        activeMs += SystemClock.elapsedRealtime() - segmentStartedAt
        state = State.PAUSED
        updateUi()
    }

    /** Carries on recording into the same file. */
    private fun resumeRecording() {
        try {
            recorder?.resume()
        } catch (e: Exception) {
            toast("Couldn't resume the recording.")
            return
        }
        segmentStartedAt = SystemClock.elapsedRealtime()
        state = State.RECORDING
        updateUi()
        handler.post(waveRunnable)
    }

    /** Stops and throws the recording away. Nothing is sent anywhere. */
    private fun cancelRecording() {
        if (state != State.RECORDING && state != State.PAUSED) return
        handler.removeCallbacks(waveRunnable)
        try {
            recorder?.stop()
        } catch (e: RuntimeException) {
            // Nothing usable was recorded; that's fine, we're discarding it anyway.
        }
        releaseRecorder()
        audioFile?.delete()
        audioFile = null
        state = State.IDLE
        updateUi()
    }

    private fun stopRecordingAndTranscribe() {
        if (state != State.RECORDING && state != State.PAUSED) return
        handler.removeCallbacks(waveRunnable)

        var recordedMs = activeMs
        if (state == State.RECORDING) {
            recordedMs += SystemClock.elapsedRealtime() - segmentStartedAt
        }
        var stoppedCleanly = true
        try {
            recorder?.stop()
        } catch (e: RuntimeException) {
            stoppedCleanly = false // thrown when nothing usable was recorded
        }
        releaseRecorder()

        val file = audioFile
        audioFile = null
        state = State.IDLE

        if (file == null || !stoppedCleanly || !file.exists() || recordedMs < MIN_DURATION_MS) {
            file?.delete()
            updateUi()
            toast("Too short. Tap, speak, then tap the check mark.")
            return
        }
        if (peakAmplitude < SPEECH_PEAK_THRESHOLD) {
            file.delete()
            updateUi()
            toast("No speech detected.")
            return
        }

        state = State.PROCESSING
        updateUi()

        val apiKey = Prefs.apiKey(this)
        val model = Prefs.model(this)
        val language = Prefs.language(this)
        transcribeJob = scope.launch {
            try {
                val text = GroqClient.transcribe(file, apiKey, model, language)
                deliver(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(e.message ?: "Transcription failed.", long = true)
            } finally {
                file.delete()
                state = State.IDLE
                updateUi()
            }
        }
    }

    private fun deliver(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) {
            toast("Nothing was transcribed.")
            return
        }
        History.record(this, text)

        val inserter = TextInsertService.instance
        if (inserter == null) {
            copyToClipboard(this, text)
            toast("Copied to clipboard. Enable the accessibility service to type automatically.", long = true)
            return
        }
        if (inserter.insertText(text) == TextInsertService.InsertResult.CLIPBOARD_ONLY) {
            toast("Couldn't type here. The text is copied, so paste it.", long = true)
        }
    }

    // ---------------------------------------------------------------- helpers

    @Suppress("DEPRECATION")
    private fun createRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()

    private fun releaseRecorder() {
        try {
            recorder?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        recorder = null
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BubbleService::class.java).setAction(ACTION_STOP), flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Whisper Bubble is running")
            .setContentText("Tap the floating mic to dictate")
            .setContentIntent(openApp)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String, long: Boolean = false) {
        Toast.makeText(
            this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        ).show()
    }
}

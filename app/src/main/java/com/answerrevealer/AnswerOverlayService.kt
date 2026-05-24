package com.answerrevealer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AnswerOverlayService : Service() {

    companion object {
        const val TAG = "OverlayService"
        const val CHANNEL_ID = "overlay_channel"
        const val NOTIFICATION_ID = 2000
        const val LONG_PRESS_TIMEOUT = 600L
    }

    private lateinit var windowManager: WindowManager
    private var floatingButton: View? = null
    private var answerBubble: TextView? = null
    private var buttonParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var geminiEngine: GeminiAnswerEngine
    private lateinit var ocrAnalyzer: OcrAnalyzer
    private var isBubbleVisible = false

    // Touch handling for drag
    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isLongPress = false
    private var hasMoved = false

    private val longPressRunnable = Runnable {
        isLongPress = true
        floatingButton?.findViewById<TextView>(R.id.tvButtonIcon)?.text = "📸"
        performOcrScan()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        geminiEngine = GeminiAnswerEngine(this)
        ocrAnalyzer = OcrAnalyzer(this)
        geminiEngine.initialize()
        createNotificationChannel()
        showFloatingButton()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        removeViews()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Answer Revealer floating overlay"
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun showFloatingButton() {
        val layoutFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        buttonParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 200
        }

        floatingButton = LayoutInflater.from(this).inflate(R.layout.overlay_button, null)

        floatingButton?.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = buttonParams!!.x
                    initialY = buttonParams!!.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isLongPress = false
                    hasMoved = false
                    handler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        hasMoved = true
                        handler.removeCallbacks(longPressRunnable)
                        buttonParams!!.x = initialX + dx
                        buttonParams!!.y = initialY + dy
                        windowManager.updateViewLayout(floatingButton, buttonParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (!hasMoved && !isLongPress) {
                        performAccessibilityScan()
                    }
                    view.findViewById<TextView>(R.id.tvButtonIcon)?.text = "🔍"
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(floatingButton, buttonParams)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to add floating button: ${e.message}", e)
        }
    }

    /**
     * Hiển thị bubble nhỏ gọn chỉ chứa "..." hoặc đáp án
     */
    private fun showBubble(text: String = "...") {
        handler.post {
            if (isBubbleVisible) {
                // Update text
                answerBubble?.text = text
                return@post
            }

            val layoutFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

            bubbleParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = 140
            }

            answerBubble = LayoutInflater.from(this).inflate(R.layout.overlay_panel, null) as TextView
            answerBubble?.text = text

            // Tap to dismiss
            answerBubble?.setOnClickListener {
                hideBubble()
            }

            try {
                windowManager.addView(answerBubble, bubbleParams)
                isBubbleVisible = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to show bubble: ${e.message}", e)
            }
        }
    }

    private fun hideBubble() {
        if (!isBubbleVisible) return
        try {
            windowManager.removeView(answerBubble)
        } catch (_: Exception) {}
        answerBubble = null
        isBubbleVisible = false
    }

    /**
     * Phương pháp 1: Quét bằng Accessibility Service
     */
    private fun performAccessibilityScan() {
        Log.d(TAG, "Starting Accessibility scan...")
        floatingButton?.findViewById<TextView>(R.id.tvButtonIcon)?.text = "⏳"

        showBubble("...")

        val a11yService = AnswerAccessibilityService.instance
        if (a11yService == null) {
            showBubble("⚠ Bật Accessibility")
            floatingButton?.findViewById<TextView>(R.id.tvButtonIcon)?.text = "🔍"
            return
        }

        scope.launch {
            try {
                val scanResult = a11yService.performScan()

                if (scanResult.hasHiddenAnswers()) {
                    val result = geminiEngine.analyzeScreen(
                        scanResult.getScreenContent(),
                        scanResult.hiddenAnswers
                    )
                    showBubble(result.answer)
                } else if (scanResult.allText.isNotEmpty()) {
                    val result = geminiEngine.analyzeScreen(
                        scanResult.getScreenContent(),
                        emptyList()
                    )
                    showBubble(result.answer)
                } else {
                    showBubble("Nhấn giữ 🔍 để OCR")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Scan error: ${e.message}", e)
                showBubble("Lỗi: ${e.message?.take(40)}")
            }

            floatingButton?.findViewById<TextView>(R.id.tvButtonIcon)?.text = "🔍"
        }
    }

    /**
     * Phương pháp 2: Quét bằng Screen Capture + OCR + AI
     */
    private fun performOcrScan() {
        Log.d(TAG, "Starting OCR scan...")

        showBubble("...")

        // Ẩn overlay tạm thời để chụp
        floatingButton?.visibility = View.INVISIBLE
        if (isBubbleVisible) answerBubble?.visibility = View.INVISIBLE

        handler.postDelayed({
            val captureService = ScreenCaptureService.instance
            if (captureService == null) {
                floatingButton?.visibility = View.VISIBLE
                if (isBubbleVisible) answerBubble?.visibility = View.VISIBLE
                fallbackToAccessibilityWithAI()
                return@postDelayed
            }

            captureService.captureScreen { bitmap ->
                handler.post {
                    floatingButton?.visibility = View.VISIBLE
                    if (isBubbleVisible) answerBubble?.visibility = View.VISIBLE
                    floatingButton?.findViewById<TextView>(R.id.tvButtonIcon)?.text = "🔍"

                    if (bitmap != null) {
                        processScreenshot(bitmap)
                    } else {
                        showBubble("Lỗi chụp màn hình")
                    }
                }
            }
        }, 200)
    }

    private fun processScreenshot(bitmap: Bitmap) {
        scope.launch {
            try {
                val ocrResult = ocrAnalyzer.recognizeText(bitmap)

                if (!ocrResult.success || ocrResult.fullText.isBlank()) {
                    val result = geminiEngine.answerWithImage(bitmap)
                    showBubble(result.answer)
                    bitmap.recycle()
                    return@launch
                }

                val result = geminiEngine.analyzeScreen(
                    ocrResult.fullText,
                    emptyList(),
                    bitmap
                )
                showBubble(result.answer)
                bitmap.recycle()

            } catch (e: Exception) {
                Log.e(TAG, "OCR error: ${e.message}", e)
                showBubble("Lỗi: ${e.message?.take(40)}")
                bitmap.recycle()
            }
        }
    }

    private fun fallbackToAccessibilityWithAI() {
        val a11yService = AnswerAccessibilityService.instance
        if (a11yService == null) {
            showBubble("Bật Accessibility hoặc Screen Capture")
            return
        }

        scope.launch {
            val scanResult = a11yService.performScan()
            if (scanResult.allText.isNotEmpty()) {
                val result = geminiEngine.analyzeScreen(
                    scanResult.getScreenContent(),
                    scanResult.hiddenAnswers
                )
                showBubble(result.answer)
            } else {
                showBubble("Không đọc được nội dung")
            }
        }
    }

    private fun removeViews() {
        try {
            floatingButton?.let { windowManager.removeView(it) }
        } catch (_: Exception) {}
        try {
            answerBubble?.let { windowManager.removeView(it) }
        } catch (_: Exception) {}
        floatingButton = null
        answerBubble = null
        isBubbleVisible = false
    }
}

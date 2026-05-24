package com.answerrevealer

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility Service - Đọc toàn bộ view tree trên màn hình
 * để tìm đáp án ẩn trong các app quiz
 */
class AnswerAccessibilityService : AccessibilityService() {

    companion object {
        const val TAG = "AnswerA11y"
        const val ACTION_SCAN = "com.answerrevealer.ACTION_SCAN"
        const val ACTION_SCAN_RESULT = "com.answerrevealer.ACTION_SCAN_RESULT"
        const val EXTRA_SCREEN_TEXT = "screen_text"
        const val EXTRA_HIDDEN_ANSWERS = "hidden_answers"
        const val EXTRA_QUESTION_DATA = "question_data"

        var instance: AnswerAccessibilityService? = null
            private set
    }

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_SCAN) {
                performScan()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val filter = IntentFilter(ACTION_SCAN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(scanReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(scanReceiver, filter)
        }
        Log.d(TAG, "Accessibility Service created")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        try { unregisterReceiver(scanReceiver) } catch (_: Exception) {}
        Log.d(TAG, "Accessibility Service destroyed")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // We mainly use on-demand scanning, not event-based
    }

    override fun onInterrupt() {
        Log.d(TAG, "Service interrupted")
    }

    /**
     * Quét toàn bộ view tree trên màn hình hiện tại
     */
    fun performScan(): ScanResult {
        val result = ScanResult()

        try {
            val rootNode = rootInActiveWindow ?: return result
            traverseNodeTree(rootNode, result, 0)
            rootNode.recycle()
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning: ${e.message}", e)
        }

        // Broadcast kết quả
        val intent = Intent(ACTION_SCAN_RESULT).apply {
            putExtra(EXTRA_SCREEN_TEXT, result.allText.joinToString("\n"))
            putExtra(EXTRA_HIDDEN_ANSWERS, ArrayList(result.hiddenAnswers))
            putExtra(EXTRA_QUESTION_DATA, result.toQuestionDataString())
        }
        sendBroadcast(intent)

        Log.d(TAG, "Scan complete: ${result.allText.size} texts, ${result.hiddenAnswers.size} hidden answers")
        return result
    }

    /**
     * Duyệt đệ quy toàn bộ node tree, tìm đáp án ẩn
     */
    private fun traverseNodeTree(node: AccessibilityNodeInfo, result: ScanResult, depth: Int) {
        try {
            // Lấy text của node
            val text = node.text?.toString()?.trim() ?: ""
            val contentDesc = node.contentDescription?.toString()?.trim() ?: ""
            val viewId = node.viewIdResourceName ?: ""
            val className = node.className?.toString() ?: ""

            // Thu thập toàn bộ text hiển thị
            if (text.isNotEmpty()) {
                result.allText.add(text)
            }
            if (contentDesc.isNotEmpty() && contentDesc != text) {
                result.allText.add(contentDesc)
            }

            // === PHÁT HIỆN ĐÁP ÁN ẨN ===

            // 1. Kiểm tra view ID chứa keyword "correct", "answer", "solution"
            val answerKeywords = listOf("correct", "answer", "solution", "is_right")
            if (viewId.isNotEmpty()) {
                val viewIdLower = viewId.lowercase()
                for (keyword in answerKeywords) {
                    if (viewIdLower.contains(keyword)) {
                        val answerText = text.ifEmpty { contentDesc }
                        if (answerText.isNotEmpty()) {
                            result.hiddenAnswers.add("[$keyword in viewId] $answerText")
                        }
                    }
                }
            }

            // 2. Kiểm tra contentDescription chứa keyword đáp án
            if (contentDesc.isNotEmpty()) {
                val descLower = contentDesc.lowercase()
                for (keyword in answerKeywords) {
                    if (descLower.contains(keyword)) {
                        result.hiddenAnswers.add("[$keyword in desc] $contentDesc")
                    }
                }
            }

            // 3. Kiểm tra node bị ẩn (invisible) nhưng có text - đáp án ẩn
            if (!node.isVisibleToUser && text.isNotEmpty()) {
                result.hiddenAnswers.add("[hidden view] $text")
                result.hiddenTexts.add(text)
            }

            // 4. Kiểm tra trạng thái checked/selected trên radio/checkbox
            if (className.contains("RadioButton") || className.contains("CheckBox") ||
                className.contains("ToggleButton")) {
                val itemText = text.ifEmpty { contentDesc }
                if (itemText.isNotEmpty()) {
                    result.addQuizOption(itemText, node.isChecked, node.isSelected)
                }
            }

            // 5. Kiểm tra elements có tag/bundle data chứa đáp án
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val extras: Bundle? = try { node.extras } catch (_: Exception) { null }
                extras?.let { bundle ->
                    val ignoredPrefixes = listOf("android.", "androidx.", "com.android.")
                    for (key in bundle.keySet()) {
                        // Bỏ qua các key hệ thống của Android
                        if (ignoredPrefixes.any { key.startsWith(it, ignoreCase = true) }) {
                            continue
                        }
                        
                        val keyLower = key.lowercase()
                        if (answerKeywords.any { keyLower.contains(it) }) {
                            val value = bundle.getString(key) ?: bundle.get(key)?.toString() ?: ""
                            if (value.isNotBlank() && value != "[]" && value != "null") {
                                result.hiddenAnswers.add("[extras:$key] $value")
                            }
                        }
                    }
                }
            }

            // 6. Kiểm tra WebView content
            if (className.contains("WebView")) {
                result.hasWebView = true
                // WebView content thường nằm trong child nodes
            }

            // 7. Phát hiện elements kiểu list/grid (câu hỏi trắc nghiệm)
            if (className.contains("ListView") || className.contains("RecyclerView") ||
                className.contains("GridView")) {
                result.hasListView = true
            }

            // Duyệt children
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                traverseNodeTree(child, result, depth + 1)
                try { child.recycle() } catch (_: Exception) {}
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error traversing node at depth $depth: ${e.message}")
        }
    }

    /**
     * Data class chứa kết quả quét
     */
    data class ScanResult(
        val allText: MutableList<String> = mutableListOf(),
        val hiddenAnswers: MutableList<String> = mutableListOf(),
        val hiddenTexts: MutableList<String> = mutableListOf(),
        val quizOptions: MutableList<QuizOption> = mutableListOf(),
        var hasWebView: Boolean = false,
        var hasListView: Boolean = false
    ) {
        fun addQuizOption(text: String, isChecked: Boolean, isSelected: Boolean) {
            quizOptions.add(QuizOption(text, isChecked, isSelected))
        }

        fun hasHiddenAnswers(): Boolean = hiddenAnswers.isNotEmpty()

        fun getScreenContent(): String = allText.joinToString("\n")

        fun toQuestionDataString(): String {
            val sb = StringBuilder()
            sb.appendLine("=== SCREEN CONTENT ===")
            allText.forEach { sb.appendLine(it) }
            if (hiddenAnswers.isNotEmpty()) {
                sb.appendLine("\n=== HIDDEN ANSWERS ===")
                hiddenAnswers.forEach { sb.appendLine(it) }
            }
            if (quizOptions.isNotEmpty()) {
                sb.appendLine("\n=== QUIZ OPTIONS ===")
                quizOptions.forEach {
                    val status = when {
                        it.isChecked -> "[CHECKED]"
                        it.isSelected -> "[SELECTED]"
                        else -> "[  ]"
                    }
                    sb.appendLine("$status ${it.text}")
                }
            }
            return sb.toString()
        }
    }

    data class QuizOption(
        val text: String,
        val isChecked: Boolean,
        val isSelected: Boolean
    )
}

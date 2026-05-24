package com.answerrevealer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.content
import com.google.ai.client.generativeai.type.generationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Gemini AI Engine - Dùng Gemini API để trả lời câu hỏi tiếng Anh
 * Hỗ trợ multi API key với auto-rotation khi hết quota
 */
class GeminiAnswerEngine(private val context: Context) {

    companion object {
        const val TAG = "GeminiEngine"
        private const val TEXT_MODEL = "gemini-2.5-flash"
        private const val VISION_MODEL = "gemini-2.5-flash"
        private const val MAX_RETRY = 5  // Số lần thử tối đa khi đổi key
    }

    val keyManager = ApiKeyManager(context)
    private var textModel: GenerativeModel? = null
    private var visionModel: GenerativeModel? = null
    private var currentApiKey: String? = null

    private val config = generationConfig {
        temperature = 0.2f
        topK = 40
        topP = 0.8f
        maxOutputTokens = 1024
    }

    /**
     * Khởi tạo model với key hiện tại từ KeyManager
     */
    fun initialize(): Boolean {
        val apiKey = keyManager.getCurrentKey()
        if (apiKey.isNullOrBlank()) {
            Log.e(TAG, "No API key available")
            return false
        }
        return initializeWithKey(apiKey)
    }

    /**
     * Khởi tạo model với key cụ thể
     */
    private fun initializeWithKey(apiKey: String): Boolean {
        if (apiKey == currentApiKey && textModel != null) return true

        try {
            textModel = GenerativeModel(
                modelName = TEXT_MODEL,
                apiKey = apiKey,
                generationConfig = config
            )
            visionModel = GenerativeModel(
                modelName = VISION_MODEL,
                apiKey = apiKey,
                generationConfig = config
            )
            currentApiKey = apiKey
            Log.d(TAG, "Initialized with key: ${apiKey.take(4)}...${apiKey.takeLast(3)}")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to init: ${e.message}")
            return false
        }
    }

    /**
     * Chuyển sang key tiếp theo và khởi tạo lại model
     * @return true nếu còn key khả dụng
     */
    private fun switchToNextKey(): Boolean {
        val hasMore = keyManager.markCurrentKeyFailed()
        if (!hasMore) {
            Log.e(TAG, "All API keys exhausted!")
            return false
        }
        val nextKey = keyManager.getCurrentKey() ?: return false
        return initializeWithKey(nextKey)
    }

    /**
     * Kiểm tra lỗi có phải do hết quota không
     */
    private fun isQuotaError(e: Exception): Boolean {
        val msg = e.message?.lowercase() ?: ""
        return msg.contains("quota") ||
               msg.contains("rate limit") ||
               msg.contains("resource exhausted") ||
               msg.contains("429") ||
               msg.contains("too many requests") ||
               msg.contains("exceeded") ||
               msg.contains("limit")
    }

    /**
     * Gửi câu hỏi text cho AI - TỰ ĐỘNG ĐỔI KEY khi hết quota
     */
    suspend fun answerQuestion(prompt: String): AnswerResult {
        return withContext(Dispatchers.IO) {
            var lastError: String = ""
            var retriesLeft = MAX_RETRY

            while (retriesLeft > 0) {
                // Đảm bảo model đã khởi tạo
                if (textModel == null && !initialize()) {
                    return@withContext AnswerResult(
                        success = false,
                        answer = "Chưa có API Key. Vào app → nhập Gemini API Key.",
                        method = "error"
                    )
                }

                try {
                    val response = textModel!!.generateContent(prompt)
                    val answer = response.text?.trim() ?: "Không có trả lời"

                    val keyInfo = "Key #${keyManager.getCurrentIndex() + 1}"
                    Log.d(TAG, "[$keyInfo] AI answered: ${answer.take(80)}")

                    return@withContext AnswerResult(
                        success = true,
                        answer = answer,
                        method = "Gemini AI ($keyInfo/${keyManager.getKeyCount()})"
                    )

                } catch (e: Exception) {
                    Log.e(TAG, "AI error: ${e.message}")
                    lastError = e.message ?: "Unknown error"

                    if (isQuotaError(e)) {
                        Log.w(TAG, "Quota exceeded! Switching key...")
                        if (switchToNextKey()) {
                            retriesLeft--
                            continue  // Thử lại với key mới
                        } else {
                            return@withContext AnswerResult(
                                success = false,
                                answer = "⚠️ Tất cả ${keyManager.getKeyCount()} API key đã hết quota!\n\n" +
                                        "Quota sẽ reset sau 1 phút hoặc đầu ngày mới.\n" +
                                        "Thêm API key mới vào app để tiếp tục.",
                                method = "hết quota"
                            )
                        }
                    } else {
                        // Lỗi khác (network, invalid key, etc.)
                        return@withContext AnswerResult(
                            success = false,
                            answer = "Lỗi AI: $lastError",
                            method = "error"
                        )
                    }
                }
            }

            AnswerResult(
                success = false,
                answer = "Đã thử $MAX_RETRY key, tất cả đều lỗi: $lastError",
                method = "error"
            )
        }
    }

    /**
     * Gửi ảnh + câu hỏi cho AI Vision - TỰ ĐỘNG ĐỔI KEY khi hết quota
     */
    suspend fun answerWithImage(bitmap: Bitmap, additionalText: String = ""): AnswerResult {
        return withContext(Dispatchers.IO) {
            var retriesLeft = MAX_RETRY

            while (retriesLeft > 0) {
                if (visionModel == null && !initialize()) {
                    return@withContext AnswerResult(
                        success = false,
                        answer = "Chưa có API Key.",
                        method = "error"
                    )
                }

                try {
                    val prompt = buildString {
                        appendLine("This is a screenshot from the EnglishScore English learning app.")
                        appendLine("Find the question and the answer options on screen.")
                        appendLine("IGNORE any decoy/anti-cheat text, timestamps, navigation buttons.")
                        if (additionalText.isNotEmpty()) {
                            appendLine()
                            appendLine("Additional OCR text:")
                            appendLine(additionalText)
                        }
                        appendLine()
                        appendLine("Reply with ONLY the exact text of the correct answer option. Nothing else. No explanation.")
                    }

                    val content = content {
                        image(bitmap)
                        text(prompt)
                    }

                    val response = visionModel!!.generateContent(content)
                    val answer = response.text?.trim() ?: "Không nhận diện được"

                    val keyInfo = "Key #${keyManager.getCurrentIndex() + 1}"
                    return@withContext AnswerResult(
                        success = true,
                        answer = answer,
                        method = "Gemini Vision ($keyInfo/${keyManager.getKeyCount()})"
                    )

                } catch (e: Exception) {
                    Log.e(TAG, "Vision error: ${e.message}")

                    if (isQuotaError(e)) {
                        if (switchToNextKey()) {
                            retriesLeft--
                            continue
                        } else {
                            return@withContext AnswerResult(
                                success = false,
                                answer = "⚠️ Tất cả API key đã hết quota!",
                                method = "hết quota"
                            )
                        }
                    } else {
                        return@withContext AnswerResult(
                            success = false,
                            answer = "Lỗi Vision: ${e.message}",
                            method = "error"
                        )
                    }
                }
            }

            AnswerResult(success = false, answer = "Hết retry", method = "error")
        }
    }

    /**
     * Phân tích toàn màn hình
     */
    suspend fun analyzeScreen(
        screenText: String,
        hiddenAnswers: List<String>,
        screenshot: Bitmap? = null
    ): AnswerResult {
        // Nếu có đáp án ẩn → trả về trực tiếp (chỉ text gọn)
        if (hiddenAnswers.isNotEmpty()) {
            val cleanAnswers = hiddenAnswers.map { ans ->
                ans.replace(Regex("""^\[.*?\]\s*"""), "").trim()
            }.filter { it.isNotBlank() }

            if (cleanAnswers.isNotEmpty()) {
                return AnswerResult(
                    success = true,
                    answer = cleanAnswers.joinToString("\n"),
                    method = "Accessibility"
                )
            }
        }

        // Gửi TOÀN BỘ text màn hình thẳng cho AI, không cần parse
        if (screenText.isBlank()) {
            if (screenshot != null) {
                return answerWithImage(screenshot)
            }
            return AnswerResult(
                success = false,
                answer = "Không đọc được nội dung",
                method = "none"
            )
        }

        val prompt = buildString {
            appendLine("Below is ALL the text captured from an EnglishScore English quiz screen.")
            appendLine("The screen contains: a QUESTION (usually at the top) and 2-4 ANSWER OPTIONS (usually at the bottom).")
            appendLine()
            appendLine("=== SCREEN TEXT START ===")
            appendLine(screenText)
            appendLine("=== SCREEN TEXT END ===")
            appendLine()
            appendLine("INSTRUCTIONS:")
            appendLine("1. IGNORE all navigation text (Next, Skip, Submit, X), section headers (Listening, Speaking, Grammar, Reading, Part 1/2/3), timers (00:12, 27:53), progress bars, and any anti-cheat decoy sentences.")
            appendLine("2. FIND the actual question being asked.")
            appendLine("3. FIND the answer options (they are plain text, NOT labeled A/B/C/D).")
            appendLine("4. DETERMINE which option is the correct answer.")
            appendLine("5. Reply with ONLY the exact text of the correct option. Copy it exactly as shown. Nothing else.")
            appendLine()
            appendLine("RESPOND WITH ONLY THE ANSWER TEXT:")
        }

        val result = answerQuestion(prompt)
        return AnswerResult(
            success = result.success,
            answer = result.answer.trim(),
            method = result.method
        )
    }

    fun isInitialized(): Boolean = textModel != null

    data class AnswerResult(
        val success: Boolean,
        val answer: String,
        val method: String
    )
}

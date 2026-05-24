package com.answerrevealer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * OCR Engine - Dùng Google ML Kit để đọc text từ ảnh chụp màn hình
 */
class OcrAnalyzer(private val context: Context) {

    companion object {
        const val TAG = "OcrAnalyzer"
    }

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Nhận diện text từ Bitmap
     */
    suspend fun recognizeText(bitmap: Bitmap): OcrResult {
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(bitmap, 0)

                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        val fullText = result.text
                        val blocks = result.textBlocks.map { block ->
                            TextBlock(
                                text = block.text,
                                lines = block.lines.map { it.text },
                                confidence = block.lines.firstOrNull()?.confidence ?: 0f,
                                boundingBox = block.boundingBox
                            )
                        }

                        Log.d(TAG, "OCR found ${blocks.size} blocks, ${fullText.length} chars")

                        cont.resume(OcrResult(
                            success = true,
                            fullText = fullText,
                            blocks = blocks
                        ))
                    }
                    .addOnFailureListener { e ->
                        Log.e(TAG, "OCR failed: ${e.message}", e)
                        cont.resume(OcrResult(
                            success = false,
                            fullText = "",
                            blocks = emptyList(),
                            error = e.message
                        ))
                    }
            } catch (e: Exception) {
                Log.e(TAG, "OCR error: ${e.message}", e)
                cont.resume(OcrResult(
                    success = false,
                    fullText = "",
                    blocks = emptyList(),
                    error = e.message
                ))
            }
        }
    }

    data class OcrResult(
        val success: Boolean,
        val fullText: String,
        val blocks: List<TextBlock>,
        val error: String? = null
    )

    data class TextBlock(
        val text: String,
        val lines: List<String>,
        val confidence: Float,
        val boundingBox: android.graphics.Rect?
    )
}

package com.answerrevealer

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * API Key Manager - Quản lý nhiều Gemini API key
 * Tự động xoay vòng khi key hiện tại hết quota
 */
class ApiKeyManager(private val context: Context) {

    companion object {
        const val TAG = "ApiKeyManager"
        const val PREF_NAME = "api_keys"
        const val KEY_LIST = "key_list"             // Danh sách key, phân cách bằng "|||"
        const val KEY_CURRENT_INDEX = "current_index"
        const val KEY_SEPARATOR = "|||"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private var keys: MutableList<String> = mutableListOf()
    private var currentIndex: Int = 0
    private var failedKeys: MutableSet<Int> = mutableSetOf() // Track keys that failed

    init {
        loadKeys()
    }

    /**
     * Lưu danh sách API keys
     */
    fun saveKeys(keyList: List<String>) {
        keys = keyList.filter { it.isNotBlank() }.toMutableList()
        currentIndex = 0
        failedKeys.clear()

        prefs.edit()
            .putString(KEY_LIST, keys.joinToString(KEY_SEPARATOR))
            .putInt(KEY_CURRENT_INDEX, 0)
            .apply()

        Log.d(TAG, "Saved ${keys.size} API keys")
    }

    /**
     * Thêm 1 key mới
     */
    fun addKey(key: String) {
        if (key.isNotBlank() && !keys.contains(key)) {
            keys.add(key)
            prefs.edit()
                .putString(KEY_LIST, keys.joinToString(KEY_SEPARATOR))
                .apply()
            Log.d(TAG, "Added key, total: ${keys.size}")
        }
    }

    /**
     * Xóa 1 key
     */
    fun removeKey(index: Int) {
        if (index in keys.indices) {
            keys.removeAt(index)
            if (currentIndex >= keys.size) currentIndex = 0
            failedKeys.remove(index)
            prefs.edit()
                .putString(KEY_LIST, keys.joinToString(KEY_SEPARATOR))
                .putInt(KEY_CURRENT_INDEX, currentIndex)
                .apply()
        }
    }

    /**
     * Lấy key hiện tại
     */
    fun getCurrentKey(): String? {
        if (keys.isEmpty()) return null
        if (currentIndex >= keys.size) currentIndex = 0
        return keys[currentIndex]
    }

    /**
     * Đánh dấu key hiện tại bị lỗi (hết quota) → chuyển sang key tiếp theo
     * Trả về true nếu còn key khả dụng, false nếu tất cả đã hết
     */
    fun markCurrentKeyFailed(): Boolean {
        if (keys.isEmpty()) return false

        failedKeys.add(currentIndex)
        Log.w(TAG, "Key #${currentIndex + 1} failed (${maskKey(keys[currentIndex])}). Failed: ${failedKeys.size}/${keys.size}")

        // Tìm key tiếp theo chưa fail
        for (i in 1..keys.size) {
            val nextIndex = (currentIndex + i) % keys.size
            if (nextIndex !in failedKeys) {
                currentIndex = nextIndex
                prefs.edit().putInt(KEY_CURRENT_INDEX, currentIndex).apply()
                Log.d(TAG, "Switched to key #${currentIndex + 1} (${maskKey(keys[currentIndex])})")
                return true
            }
        }

        // Tất cả key đã fail → reset và thử lại từ đầu
        Log.w(TAG, "All ${keys.size} keys failed! Resetting...")
        failedKeys.clear()
        currentIndex = 0
        prefs.edit().putInt(KEY_CURRENT_INDEX, 0).apply()
        return false
    }

    /**
     * Reset trạng thái failed (ví dụ khi sang ngày mới, quota reset)
     */
    fun resetFailedKeys() {
        failedKeys.clear()
        currentIndex = 0
        prefs.edit().putInt(KEY_CURRENT_INDEX, 0).apply()
        Log.d(TAG, "Reset all failed keys")
    }

    /**
     * Lấy thông tin trạng thái
     */
    fun getStatusInfo(): String {
        if (keys.isEmpty()) return "Chưa có API Key nào"
        return buildString {
            appendLine("📊 API Keys: ${keys.size} key")
            keys.forEachIndexed { i, key ->
                val status = when {
                    i == currentIndex -> "🟢 Đang dùng"
                    i in failedKeys -> "🔴 Hết quota"
                    else -> "⚪ Chờ"
                }
                appendLine("  ${i + 1}. ${maskKey(key)} - $status")
            }
            appendLine("⚡ Khả dụng: ${keys.size - failedKeys.size}/${keys.size}")
        }
    }

    fun getKeyCount(): Int = keys.size
    fun getCurrentIndex(): Int = currentIndex
    fun getAvailableCount(): Int = keys.size - failedKeys.size

    /**
     * Load keys từ SharedPreferences
     */
    private fun loadKeys() {
        val saved = prefs.getString(KEY_LIST, "") ?: ""
        keys = if (saved.isNotEmpty()) {
            saved.split(KEY_SEPARATOR).filter { it.isNotBlank() }.toMutableList()
        } else {
            // Migrate từ old single key format
            val oldKey = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                .getString("gemini_api_key", "") ?: ""
            if (oldKey.isNotEmpty()) {
                mutableListOf(oldKey)
            } else {
                mutableListOf()
            }
        }
        currentIndex = prefs.getInt(KEY_CURRENT_INDEX, 0).coerceIn(0, maxOf(keys.size - 1, 0))
    }

    /**
     * Mask key cho hiển thị an toàn: AIza...xyz
     */
    private fun maskKey(key: String): String {
        if (key.length <= 8) return "***"
        return "${key.take(4)}...${key.takeLast(3)}"
    }
}

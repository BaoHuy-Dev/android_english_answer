package com.answerrevealer

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.answerrevealer.databinding.ActivityMainBinding

/**
 * MainActivity - Setup permissions, multi API key management, Start/Stop service
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var keyManager: ApiKeyManager
    private var isServiceRunning = false

    private val screenCaptureRequest = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.resultCode = result.resultCode
            ScreenCaptureService.resultData = result.data
            startScreenCaptureService()
            Toast.makeText(this, "✅ Screen Capture đã sẵn sàng", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "⚠️ Screen Capture bị từ chối. Vẫn dùng Accessibility + AI.", Toast.LENGTH_LONG).show()
        }
        updateStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        keyManager = ApiKeyManager(this)
        setupButtons()
        loadSavedKeys()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun setupButtons() {
        // Step 1: Accessibility
        binding.btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Tìm 'Answer Revealer' và bật lên", Toast.LENGTH_LONG).show()
        }

        // Step 2: Overlay
        binding.btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ))
            } else {
                Toast.makeText(this, "✅ Đã có quyền Overlay", Toast.LENGTH_SHORT).show()
            }
        }

        // Step 3: Save API Keys (multi-key)
        binding.btnSaveKey.setOnClickListener {
            val input = binding.etApiKey.text.toString().trim()
            if (input.isNotEmpty()) {
                // Parse nhiều key: tách bằng dấu xuống dòng, dấu phẩy, hoặc dấu chấm phẩy
                val keys = input.split("\n", ",", ";")
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it.length >= 10 }

                if (keys.isEmpty()) {
                    Toast.makeText(this, "⚠️ Không tìm thấy API key hợp lệ", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                keyManager.saveKeys(keys)
                Toast.makeText(this, "✅ Đã lưu ${keys.size} API key", Toast.LENGTH_SHORT).show()
                updateStatus()
            } else {
                Toast.makeText(this, "⚠️ Nhập ít nhất 1 API Key", Toast.LENGTH_SHORT).show()
            }
        }

        // View key status
        binding.btnViewKeys.setOnClickListener {
            showKeyStatusDialog()
        }

        // Start/Stop
        binding.btnStart.setOnClickListener {
            if (isServiceRunning) {
                stopOverlayService()
            } else {
                startServices()
            }
        }
    }

    private fun showKeyStatusDialog() {
        val info = keyManager.getStatusInfo()
        AlertDialog.Builder(this, com.google.android.material.R.style.ThemeOverlay_Material3_MaterialAlertDialog)
            .setTitle("📊 Trạng thái API Keys")
            .setMessage(info)
            .setPositiveButton("OK", null)
            .setNeutralButton("Reset") { _, _ ->
                keyManager.resetFailedKeys()
                Toast.makeText(this, "✅ Đã reset trạng thái tất cả key", Toast.LENGTH_SHORT).show()
                updateStatus()
            }
            .show()
    }

    private fun startServices() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "⚠️ Cần cho phép hiển thị Overlay", Toast.LENGTH_LONG).show()
            return
        }

        // Start overlay service
        startOverlayService()

        // Request screen capture (optional)
        requestScreenCapture()

        isServiceRunning = true
        updateStartButton()
        Toast.makeText(this, "🚀 Đã bật! Mở app quiz và nhấn nút 🔍", Toast.LENGTH_LONG).show()

        // Minimize app
        moveTaskToBack(true)
    }

    private fun requestScreenCapture() {
        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureRequest.launch(projectionManager.createScreenCaptureIntent())
        } catch (_: Exception) {
            Toast.makeText(this, "Screen Capture không khả dụng.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startOverlayService() {
        val intent = Intent(this, AnswerOverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun startScreenCaptureService() {
        val intent = Intent(this, ScreenCaptureService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopOverlayService() {
        stopService(Intent(this, AnswerOverlayService::class.java))
        stopService(Intent(this, ScreenCaptureService::class.java))
        isServiceRunning = false
        updateStartButton()
        Toast.makeText(this, "⏹ Đã dừng", Toast.LENGTH_SHORT).show()
    }

    private fun loadSavedKeys() {
        keyManager = ApiKeyManager(this)
        if (keyManager.getKeyCount() > 0) {
            binding.etApiKey.setText("(${keyManager.getKeyCount()} key đã lưu)")
        }
    }

    private fun updateStatus() {
        val a11yOk = isAccessibilityEnabled()
        val overlayOk = Settings.canDrawOverlays(this)
        val keysOk = keyManager.getKeyCount() > 0

        // Update checkmarks
        binding.ivStep1Check.setImageResource(
            if (a11yOk) android.R.drawable.checkbox_on_background
            else android.R.drawable.checkbox_off_background
        )
        binding.ivStep2Check.setImageResource(
            if (overlayOk) android.R.drawable.checkbox_on_background
            else android.R.drawable.checkbox_off_background
        )
        binding.ivStep3Check.setImageResource(
            if (keysOk) android.R.drawable.checkbox_on_background
            else android.R.drawable.checkbox_off_background
        )

        // Key count info
        if (keysOk) {
            binding.tvKeyInfo.text = "🔑 ${keyManager.getAvailableCount()}/${keyManager.getKeyCount()} key khả dụng"
            binding.tvKeyInfo.visibility = android.view.View.VISIBLE
        } else {
            binding.tvKeyInfo.visibility = android.view.View.GONE
        }

        // Status
        val allReady = overlayOk && (a11yOk || keysOk)
        binding.tvStatus.text = if (allReady) {
            getString(R.string.status_ready)
        } else {
            buildString {
                appendLine(getString(R.string.status_not_ready))
                if (!a11yOk) appendLine("• Chưa bật Accessibility Service")
                if (!overlayOk) appendLine("• Chưa cho phép Overlay")
                if (!keysOk) appendLine("• Chưa nhập API Key")
            }.trim()
        }

        binding.tvStatus.setTextColor(
            if (allReady) getColor(R.color.success)
            else getColor(R.color.warning)
        )

        binding.btnStart.isEnabled = allReady
        updateStartButton()
    }

    private fun updateStartButton() {
        binding.btnStart.text = if (isServiceRunning) getString(R.string.btn_stop)
        else getString(R.string.btn_start)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
        return enabledServices.any {
            it.resolveInfo?.serviceInfo?.packageName == packageName
        }
    }
}

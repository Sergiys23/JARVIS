package com.isado.aiphoneagent

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.isado.aiphoneagent.databinding.ActivityMainBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private var _binding: ActivityMainBinding? = null
    private val binding get() = checkNotNull(_binding)
    private val handler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private lateinit var secureStore: PrometheusSecureStore
    private val conversation = mutableListOf<Pair<String, String>>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStatus()
        val denied = it.filterValues { granted -> !granted }.keys
        if (denied.isEmpty()) {
            Toast.makeText(this, "Запитані дозволи надано.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Частину дозволів не надано. Їх можна змінити в налаштуваннях Android.", Toast.LENGTH_LONG).show()
        }
    }

    private val screenUpdater = object : Runnable {
        override fun run() {
            updateScreen()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        secureStore = PrometheusSecureStore(this)
        binding.serverUrlInput.setText(secureStore.get("server_url"))
        setupButtons()
        updatePermissionStatus()
        handler.post(screenUpdater)
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) updatePermissionStatus()
    }

    private fun setupButtons() {
        binding.requestPermissionsButton.setOnClickListener {
            val requested = mutableListOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CAMERA,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= 33) {
                requested.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            val missing = requested.distinct().filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) {
                Toast.makeText(this, "Усі запитані системні дозволи вже надані.", Toast.LENGTH_SHORT).show()
            } else {
                permissionLauncher.launch(missing.toTypedArray())
            }
        }

        binding.accessibilitySettingsButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.saveConnectionButton.setOnClickListener {
            val url = binding.serverUrlInput.text.toString().trim().trimEnd('/')
            val token = binding.deviceTokenInput.text.toString().trim()
            if (!url.startsWith("https://") || token.length < 32) {
                showResult("Потрібні HTTPS-адреса та токен пристрою довжиною щонайменше 32 символи.")
                return@setOnClickListener
            }
            try {
                secureStore.put("server_url", url)
                secureStore.put("device_token", token)
                binding.deviceTokenInput.text?.clear()
                showResult("Захищені налаштування збережено в Android Keystore.")
            } catch (error: Exception) {
                showResult("Не вдалося зберегти налаштування: ${error.message ?: "помилка сховища"}")
            }
        }

        binding.executeButton.setOnClickListener {
            val command = binding.commandInput.text.toString().trim()
            if (command.isEmpty()) {
                Toast.makeText(this, "Введи повідомлення або команду", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.commandInput.text?.clear()
            executeCommand(command)
        }
        binding.refreshButton.setOnClickListener { updateScreen() }
        binding.backButton.setOnClickListener { executeCommand("назад") }
        binding.homeButton.setOnClickListener { executeCommand("додому") }
    }

    private fun updatePermissionStatus() {
        val checks = mutableListOf(
            "Мікрофон" to Manifest.permission.RECORD_AUDIO,
            "Камера" to Manifest.permission.CAMERA,
            "Геолокація" to Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) checks.add("Сповіщення" to Manifest.permission.POST_NOTIFICATIONS)
        val lines = checks.map { (label, permission) ->
            val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
            "${if (granted) "✓" else "○"} $label: ${if (granted) "дозволено" else "не надано"}"
        }.toMutableList()

        val enabledServices = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val serviceName = ComponentName(this, AIAccessibilityService::class.java).flattenToString()
        val accessibilityEnabled = enabledServices.split(':').any { it.equals(serviceName, ignoreCase = true) }
        lines.add("${if (accessibilityEnabled) "✓" else "○"} Керування телефоном: ${if (accessibilityEnabled) "увімкнено" else "не увімкнено"}")
        lines.add("○ Демонстрація екрана: запускатиметься окремим системним підтвердженням")
        lines.add("○ Файли: доступ надаватиметься окремо для вибраних документів")
        binding.permissionsStatusText.text = lines.joinToString("\n")
    }

    private fun isDeviceCommand(command: String): Boolean {
        val value = command.trim().lowercase()
        return value in setOf("назад", "додому", "онови екран", "оновити екран") ||
            value.contains("повернись назад") ||
            value.contains("поверни назад") ||
            value.contains("головний екран") ||
            value.contains("на головну") ||
            value.contains("прокрути вниз") ||
            value.contains("гортай вниз") ||
            value.contains("скроль вниз") ||
            value.contains("прокрути вгору") ||
            value.contains("гортай вгору") ||
            value.contains("скроль вгору") ||
            value.startsWith("натисни ") ||
            value.startsWith("відкрий ") ||
            value.startsWith("введи ") ||
            value.startsWith("напиши ")
    }

    private fun executeCommand(command: String) {
        if (!isDeviceCommand(command)) {
            askCloudAssistant(command)
            return
        }
        val service = AIAccessibilityService.instance
        if (service == null) {
            showResult("Сервіс керування телефоном не підключений. Увімкни ПРОМЕТЕЙ у системних налаштуваннях Спеціальних можливостей.")
            return
        }
        val normalized = command.trim().lowercase()
        when {
            normalized == "назад" || normalized.contains("повернись назад") ||
                normalized.contains("поверни назад") -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                showResult(if (success) "Виконано: назад" else "Android відхилив дію «назад».")
            }
            normalized == "додому" || normalized.contains("головний екран") ||
                normalized.contains("на головну") -> {
                val success = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                showResult(if (success) "Виконано: головний екран" else "Android відхилив перехід на головний екран.")
            }
            normalized.contains("прокрути вниз") || normalized.contains("гортай вниз") ||
                normalized.contains("скроль вниз") -> showResult(service.executeAction(actionJson("SCROLL_FORWARD", "")))
            normalized.contains("прокрути вгору") || normalized.contains("гортай вгору") ||
                normalized.contains("скроль вгору") -> showResult(service.executeAction(actionJson("SCROLL_BACKWARD", "")))
            normalized.startsWith("натисни ") ->
                showResult(service.executeAction(actionJson("CLICK_TEXT", command.substringAfter("натисни ").trim())))
            normalized.startsWith("відкрий ") ->
                showResult(service.executeAction(actionJson("CLICK_TEXT", command.substringAfter("відкрий ").trim())))
            normalized.startsWith("введи ") ->
                showResult(service.executeAction(actionJson("INPUT_TEXT", command.substringAfter("введи ").trim())))
            normalized.startsWith("напиши ") ->
                showResult(service.executeAction(actionJson("INPUT_TEXT", command.substringAfter("напиши ").trim())))
            else -> {
                updateScreen()
                showResult("Екран оновлено.")
            }
        }
    }

    private fun actionJson(action: String, value: String): String =
        org.json.JSONObject().put("action", action).put("value", value).toString()

    private fun askCloudAssistant(message: String) {
        val baseUrl = secureStore.get("server_url")
        val token = secureStore.get("device_token")
        if (baseUrl.isBlank() || token.isBlank()) {
            showResult("Хмарне ядро не налаштоване. Вкажи HTTPS-адресу backend і токен пристрою, потім збережи підключення.")
            return
        }
        binding.executeButton.isEnabled = false
        binding.aiResultText.text = "ПРОМЕТЕЙ обробляє повідомлення…"
        val historySnapshot = conversation.toList()
        networkExecutor.execute {
            try {
                val answer = PrometheusApiClient(baseUrl, token).respond(message, historySnapshot)
                runOnUiThread {
                    conversation.add("user" to message)
                    conversation.add("assistant" to answer)
                    while (conversation.size > 12) conversation.removeAt(0)
                    binding.aiResultText.text = answer
                    binding.executeButton.isEnabled = true
                }
            } catch (error: Exception) {
                runOnUiThread {
                    binding.aiResultText.text = "Помилка зв'язку з ПРОМЕТЕЄМ: ${error.message ?: "невідома помилка"}"
                    binding.executeButton.isEnabled = true
                }
            }
        }
    }

    private fun showResult(text: String) {
        binding.aiResultText.text = text
        updateScreen()
    }

    private fun updateScreen() {
        val connected = AIAccessibilityService.serviceConnected
        binding.statusText.text = if (connected) "🟢 КЕРУВАННЯ ТЕЛЕФОНОМ ПІДКЛЮЧЕНО" else "⚪ КЕРУВАННЯ ТЕЛЕФОНОМ НЕ ПІДКЛЮЧЕНО"
        binding.eventsText.text = "ПОДІЇ: ${AIAccessibilityService.eventCount}"
        val screen = AIAccessibilityService.latestScreen
        binding.screenText.text = if (screen.isBlank()) "ДАНІ ЕКРАНА ПОКИ НЕДОСТУПНІ" else "ДАНІ ЕКРАНА (доступні сервісу):\n\n$screen"
    }

    override fun onDestroy() {
        handler.removeCallbacks(screenUpdater)
        networkExecutor.shutdownNow()
        _binding = null
        super.onDestroy()
    }
}
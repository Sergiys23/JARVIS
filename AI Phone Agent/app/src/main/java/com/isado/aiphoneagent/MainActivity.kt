package com.isado.aiphoneagent

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.isado.aiphoneagent.databinding.ActivityMainBinding
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private var _binding: ActivityMainBinding? = null
    private val binding get() = checkNotNull(_binding)
    private val handler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private lateinit var secureStore: PrometheusSecureStore
    private val conversation = mutableListOf<Pair<String, String>>()
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var voiceSessionActive = false
    private var recognitionInProgress = false
    private var torchOn = false
    private var awaitingTorchDecision = false
    private var awaitingTorchEnableConfirmation = false
    private var torchCameraId: String? = null

    private val torchCheck = Runnable {
        if (torchOn) {
            awaitingTorchDecision = true
            speak("Ліхтарик увімкнений уже дві хвилини. Залишити його увімкненим? Скажи так або ні.")
            handler.postDelayed({
                if (awaitingTorchDecision && torchOn) {
                    awaitingTorchDecision = false
                    setTorch(false, "Не отримав відповіді. Ліхтарик вимкнено для економії заряду.")
                }
            }, 15000)
            handler.postDelayed({ if (awaitingTorchDecision && !voiceSessionActive) startVoiceRecognition() }, 900)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStatus()
        val denied = it.filterValues { granted -> !granted }.keys
        if (denied.isEmpty()) {
            Toast.makeText(this, "Запитані дозволи надано.", Toast.LENGTH_SHORT).show()
            if (!voiceSessionActive && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startVoiceSession()
            }
        } else Toast.makeText(this, "Частину дозволів не надано. Їх можна змінити в налаштуваннях Android.", Toast.LENGTH_LONG).show()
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
        textToSpeech = TextToSpeech(this, this)
        setupSpeechRecognizer()
        setupButtons()
        updatePermissionStatus()
        handler.post(screenUpdater)
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            val result = textToSpeech?.setLanguage(Locale.forLanguageTag("uk-UA"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                ttsReady = false
                binding.voiceStatusText.text = "Український голос недоступний у системному TTS."
            } else {
                textToSpeech?.setSpeechRate(0.96f)
                textToSpeech?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        handler.post { if (voiceSessionActive) scheduleNextListening() }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handler.post { if (voiceSessionActive) scheduleNextListening() }
                    }
                })
                binding.voiceStatusText.text = "Голосовий модуль готовий. Натисни «Почати розмову»."
            }
        } else binding.voiceStatusText.text = "Не вдалося запустити синтез мовлення."
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) updatePermissionStatus()
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            binding.voiceStatusText.text = "На пристрої немає доступного сервісу розпізнавання мовлення."
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer ->
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    recognitionInProgress = true
                    binding.voiceStatusText.text = "🟢 Слухаю. Говори природно, без ключового слова."
                }
                override fun onBeginningOfSpeech() { binding.voiceStatusText.text = "Розпізнаю голос…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { binding.voiceStatusText.text = "Обробляю сказане…" }
                override fun onError(error: Int) {
                    recognitionInProgress = false
                    binding.voiceStatusText.text = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не почув фразу. Продовжую слухати…"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Немає дозволу на мікрофон."
                        else -> "Помилка розпізнавання ($error)."
                    }
                    if (awaitingTorchDecision) {
                        awaitingTorchDecision = false
                        setTorch(false, "Не вдалося отримати відповідь. Ліхтарик вимкнено.")
                    } else if (voiceSessionActive && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        scheduleNextListening(500)
                    } else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        stopVoiceSession("Немає дозволу на мікрофон.")
                    }
                }
                override fun onResults(results: Bundle?) {
                    recognitionInProgress = false
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    binding.voiceStatusText.text = if (spoken.isBlank()) "Не почув фразу." else "Ти: $spoken"
                    if (spoken.isNotBlank()) handleVoiceCommand(spoken)
                    else if (voiceSessionActive) scheduleNextListening(350)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun startVoiceSession() {
        if (voiceSessionActive) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        voiceSessionActive = true
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO))
        }
        try {
            ContextCompat.startForegroundService(this, Intent(this, VoiceSessionService::class.java).apply {
                action = VoiceSessionService.ACTION_START
            })
        } catch (error: Exception) {
            voiceSessionActive = false
            binding.voiceStatusText.text = "Не вдалося запустити фонову сесію: ${error.message}"
            return
        }
        binding.voiceButton.text = "■ ЗАВЕРШИТИ РОЗМОВУ"
        binding.voiceStatusText.text = "Розмову розпочато. Говори звичайно, без звертання на ім'я."
        startVoiceRecognition()
    }

    private fun stopVoiceSession(message: String = "Голосову розмову завершено.") {
        voiceSessionActive = false
        recognitionInProgress = false
        try {
            startService(Intent(this, VoiceSessionService::class.java).apply { action = VoiceSessionService.ACTION_STOP })
        } catch (_: Exception) {}
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        try { textToSpeech?.stop() } catch (_: Exception) {}
        binding.voiceButton.text = "🎙 ПОЧАТИ РОЗМОВУ"
        binding.voiceStatusText.text = message
    }

    private fun scheduleNextListening(delayMs: Long = 650) {
        if (!voiceSessionActive) return
        handler.postDelayed({
            if (voiceSessionActive && !recognitionInProgress) startVoiceRecognition()
        }, delayMs)
    }

    private fun startVoiceRecognition() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            binding.voiceStatusText.text = "Спочатку надай дозвіл на мікрофон."
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        if (speechRecognizer == null) setupSpeechRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uk-UA")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uk-UA")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (error: Exception) {
            recognitionInProgress = false
            binding.voiceStatusText.text = "Не вдалося запустити мікрофон: ${error.message}"
            if (voiceSessionActive) scheduleNextListening(1200)
        }
    }

    private fun handleVoiceCommand(raw: String) {
        val command = raw.lowercase(Locale.forLanguageTag("uk-UA")).trim()
        if (awaitingTorchEnableConfirmation) {
            awaitingTorchEnableConfirmation = false
            when {
                command.contains("так") || command.contains("увімк") || command.contains("давай") || command.contains("потрібно") ->
                    setTorch(true, "Зрозумів. Вмикаю ліхтарик.")
                command.contains("ні") || command.contains("не треба") || command.contains("не потрібно") ->
                    speak("Добре, ліхтарик не вмикаю.")
                else -> {
                    speak("Не впевнений, що ти хочеш увімкнути ліхтарик. Не вмикаю.")
                }
            }
            return
        }
        if (awaitingTorchDecision) {
            awaitingTorchDecision = false
            handler.removeCallbacks(torchCheck)
            when {
                command.contains("так") || command.contains("залиш") || command.contains("потрібен") -> {
                    speak("Добре, залишаю ліхтарик увімкненим ще на дві хвилини.")
                    handler.postDelayed(torchCheck, 120000)
                }
                command.contains("ні") || command.contains("вимк") || command.contains("досить") -> setTorch(false, "Вимикаю ліхтарик.")
                else -> {
                    speak("Не зрозумів відповідь. Вимикаю ліхтарик з міркувань економії заряду.")
                    setTorch(false, "Ліхтарик вимкнено.")
                }
            }
            return
        }
        when {
            command.contains("темно") || command.contains("нічого не бачу") ||
                command.contains("погане освітлення") || command.contains("не вистачає світла") -> {
                awaitingTorchEnableConfirmation = true
                speak("Схоже, тобі бракує світла. Увімкнути ліхтарик?")
            }
            command.contains("ліхтар") && (command.contains("увімк") || command.contains("включ") || command.contains("запали")) ->
                setTorch(true, "Вмикаю ліхтарик.")
            command.contains("ліхтар") && (command.contains("вимк") || command.contains("погаси")) ->
                setTorch(false, "Вимикаю ліхтарик.")
            command.contains("назад") -> executeCommand("назад")
            command.contains("додому") || command.contains("на головну") -> executeCommand("додому")
            command.contains("прокрути вниз") || command.contains("гортай вниз") -> executeCommand("прокрути вниз")
            command.contains("прокрути вгору") || command.contains("гортай вгору") -> executeCommand("прокрути вгору")
            command.startsWith("натисни ") || command.startsWith("відкрий ") || command.startsWith("введи ") ->
                executeCommand(raw)
            else -> askCloudAssistant(raw)
        }
    }

    private fun setTorch(enabled: Boolean, response: String) {
        try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            val cameraId = torchCameraId ?: manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: throw IllegalStateException("На пристрої не знайдено спалах.")
            torchCameraId = cameraId
            manager.setTorchMode(cameraId, enabled)
            torchOn = enabled
            handler.removeCallbacks(torchCheck)
            awaitingTorchDecision = false
            awaitingTorchEnableConfirmation = false
            if (enabled) handler.postDelayed(torchCheck, 120000)
            speak(response)
            binding.voiceStatusText.text = response
        } catch (error: Exception) {
            torchOn = false
            speak("Не вдалося керувати ліхтариком. Перевір доступ до камери.")
            binding.voiceStatusText.text = "Помилка ліхтарика: ${error.message}"
        }
    }

    private fun speak(text: String) {
        binding.aiResultText.text = text
        if (ttsReady) {
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "prometheus_voice")
        } else if (voiceSessionActive) {
            scheduleNextListening(900)
        }
    }

    private fun setupButtons() {
        binding.voiceButton.setOnClickListener {
            if (voiceSessionActive) stopVoiceSession()
            else startVoiceSession()
        }
        binding.requestPermissionsButton.setOnClickListener {
            val requested = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA,
                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) requested.add(Manifest.permission.POST_NOTIFICATIONS)
            val missing = requested.distinct().filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) Toast.makeText(this, "Усі запитані системні дозволи вже надано.", Toast.LENGTH_SHORT).show()
            else permissionLauncher.launch(missing.toTypedArray())
        }
        binding.accessibilitySettingsButton.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        binding.saveConnectionButton.setOnClickListener {
            val url = binding.serverUrlInput.text.toString().trim().trimEnd('/')
            val token = binding.deviceTokenInput.text.toString().trim()
            if (!url.startsWith("https://") || token.length < 32) {
                showResult("Потрібні HTTPS-адреса та токен пристрою довжиною щонайменше 32 символи.")
                return@setOnClickListener
            }
            try {
                secureStore.put("server_url", url); secureStore.put("device_token", token)
                binding.deviceTokenInput.text?.clear()
                showResult("Захищені налаштування збережено в Android Keystore.")
            } catch (error: Exception) { showResult("Не вдалося зберегти налаштування: ${error.message ?: "помилка сховища"}") }
        }
        binding.executeButton.setOnClickListener {
            val command = binding.commandInput.text.toString().trim()
            if (command.isEmpty()) { Toast.makeText(this, "Скористайся мікрофоном або введи повідомлення", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            binding.commandInput.text?.clear(); executeCommand(command)
        }
        binding.refreshButton.setOnClickListener { updateScreen() }
        binding.backButton.setOnClickListener { executeCommand("назад") }
        binding.homeButton.setOnClickListener { executeCommand("додому") }
    }

    private fun updatePermissionStatus() {
        val checks = mutableListOf("Мікрофон" to Manifest.permission.RECORD_AUDIO,
            "Камера" to Manifest.permission.CAMERA, "Геолокація" to Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) checks.add("Сповіщення" to Manifest.permission.POST_NOTIFICATIONS)
        val lines = checks.map { (label, permission) ->
            val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
            "${if (granted) "✓" else "○"} $label: ${if (granted) "дозволено" else "не надано"}"
        }.toMutableList()
        val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val serviceName = ComponentName(this, AIAccessibilityService::class.java).flattenToString()
        val accessibilityEnabled = enabledServices.split(':').any { it.equals(serviceName, ignoreCase = true) }
        lines.add("${if (accessibilityEnabled) "✓" else "○"} Керування телефоном: ${if (accessibilityEnabled) "увімкнено" else "не увімкнено"}")
        lines.add("○ Демонстрація екрана: окреме системне підтвердження")
        lines.add("○ Файли: доступ для вибраних документів")
        binding.permissionsStatusText.text = lines.joinToString("\n")
    }

    private fun isDeviceCommand(command: String): Boolean {
        val value = command.trim().lowercase()
        return value in setOf("назад", "додому", "онови екран", "оновити екран") ||
            value.contains("повернись назад") || value.contains("поверни назад") ||
            value.contains("головний екран") || value.contains("на головну") ||
            value.contains("прокрути вниз") || value.contains("гортай вниз") || value.contains("скроль вниз") ||
            value.contains("прокрути вгору") || value.contains("гортай вгору") || value.contains("скроль вгору") ||
            value.startsWith("натисни ") || value.startsWith("відкрий ") ||
            value.startsWith("введи ") || value.startsWith("напиши ")
    }

    private fun executeCommand(command: String) {
        if (!isDeviceCommand(command)) { askCloudAssistant(command); return }
        val service = AIAccessibilityService.instance
        if (service == null) { speak("Сервіс керування телефоном не підключений. Перевір спеціальні можливості."); return }
        val normalized = command.trim().lowercase()
        when {
            normalized == "назад" || normalized.contains("повернись назад") || normalized.contains("поверни назад") -> {
                val ok = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                speak(if (ok) "Виконано: назад." else "Android відхилив дію.")
            }
            normalized == "додому" || normalized.contains("головний екран") || normalized.contains("на головну") -> {
                val ok = service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                speak(if (ok) "Повертаюся на головний екран." else "Android відхилив дію.")
            }
            normalized.contains("прокрути вниз") || normalized.contains("гортай вниз") || normalized.contains("скроль вниз") ->
                speak(service.executeAction(actionJson("SCROLL_FORWARD", "")))
            normalized.contains("прокрути вгору") || normalized.contains("гортай вгору") || normalized.contains("скроль вгору") ->
                speak(service.executeAction(actionJson("SCROLL_BACKWARD", "")))
            normalized.startsWith("натисни ") -> speak(service.executeAction(actionJson("CLICK_TEXT", command.substringAfter("натисни ").trim())))
            normalized.startsWith("відкрий ") -> speak(service.executeAction(actionJson("CLICK_TEXT", command.substringAfter("відкрий ").trim())))
            normalized.startsWith("введи ") -> speak(service.executeAction(actionJson("INPUT_TEXT", command.substringAfter("введи ").trim())))
            normalized.startsWith("напиши ") -> speak(service.executeAction(actionJson("INPUT_TEXT", command.substringAfter("напиши ").trim())))
            else -> { updateScreen(); speak("Екран оновлено.") }
        }
    }

    private fun actionJson(action: String, value: String): String =
        org.json.JSONObject().put("action", action).put("value", value).toString()

    private fun askCloudAssistant(message: String) {
        val baseUrl = secureStore.get("server_url")
        val token = secureStore.get("device_token")
        if (baseUrl.isBlank() || token.isBlank()) { speak("Хмарне ядро ще не налаштоване. Локальні голосові команди вже доступні."); return }
        binding.executeButton.isEnabled = false
        binding.aiResultText.text = "ПРОМЕТЕЙ обробляє повідомлення…"
        val historySnapshot = conversation.toList()
        networkExecutor.execute {
            try {
                val answer = PrometheusApiClient(baseUrl, token).respond(message, historySnapshot)
                runOnUiThread {
                    conversation.add("user" to message); conversation.add("assistant" to answer)
                    while (conversation.size > 12) conversation.removeAt(0)
                    binding.executeButton.isEnabled = true; speak(answer)
                }
            } catch (error: Exception) {
                runOnUiThread { binding.executeButton.isEnabled = true; speak("Помилка зв'язку: ${error.message ?: "невідома помилка"}") }
            }
        }
    }

    private fun showResult(text: String) { binding.aiResultText.text = text; updateScreen() }

    private fun updateScreen() {
        val connected = AIAccessibilityService.serviceConnected
        binding.statusText.text = if (connected) "🟢 КЕРУВАННЯ ТЕЛЕФОНОМ ПІДКЛЮЧЕНО" else "⚪ КЕРУВАННЯ ТЕЛЕФОНОМ НЕ ПІДКЛЮЧЕНО"
        binding.eventsText.text = "ПОДІЇ: ${AIAccessibilityService.eventCount}"
        val screen = AIAccessibilityService.latestScreen
        binding.screenText.text = if (screen.isBlank()) "ДАНІ ЕКРАНА ПОКИ НЕДОСТУПНІ" else "ДАНІ ЕКРАНА (доступні сервісу):\n\n$screen"
    }

    override fun onPause() {
        // The foreground service keeps the user-started session visible while the app is backgrounded.
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        textToSpeech?.stop(); textToSpeech?.shutdown(); textToSpeech = null
        if (torchOn) { try { setTorch(false, "Ліхтарик вимкнено під час закриття ПРОМЕТЕЯ.") } catch (_: Exception) {} }
        networkExecutor.shutdownNow()
        _binding = null
        super.onDestroy()
    }
}
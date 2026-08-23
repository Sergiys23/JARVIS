package com.isado.aiphoneagent

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.isado.aiphoneagent.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private var _binding: ActivityMainBinding? = null

    private val binding: ActivityMainBinding
        get() = checkNotNull(_binding)

    private val handler =
        Handler(Looper.getMainLooper())

    private val screenUpdater =
        object : Runnable {

            override fun run() {

                updateScreen()

                handler.postDelayed(
                    this,
                    500
                )
            }
        }

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {

        super.onCreate(savedInstanceState)

        _binding =
            ActivityMainBinding.inflate(
                layoutInflater
            )

        setContentView(binding.root)

        setupButtons()

        handler.post(
            screenUpdater
        )
    }

    private fun setupButtons() {

        binding.executeButton.setOnClickListener {

            val command =
                binding.commandInput.text
                    .toString()
                    .trim()

            if (command.isEmpty()) {

                Toast.makeText(
                    this,
                    "Введи команду",
                    Toast.LENGTH_SHORT
                ).show()

                return@setOnClickListener
            }

            executeCommand(command)
        }

        binding.refreshButton.setOnClickListener {

            updateScreen()
        }

        binding.backButton.setOnClickListener {

            executeCommand("назад")
        }

        binding.homeButton.setOnClickListener {

            executeCommand("додому")
        }
    }

    private fun executeCommand(
        command: String
    ) {

        val service =
            AIAccessibilityService.instance

        if (service == null) {

            binding.aiResultText.text =
                "🔴 Accessibility Service не підключений"

            return
        }

        val normalized =
            command
                .trim()
                .lowercase()

        when {

            normalized == "назад" ||
                    normalized.contains("повернись назад") ||
                    normalized.contains("поверни назад") -> {

                service.performGlobalAction(
                    1
                )

                showResult(
                    "← Виконано: назад"
                )
            }

            normalized == "додому" ||
                    normalized.contains("головний екран") ||
                    normalized.contains("на головну") -> {

                service.performGlobalAction(
                    2
                )

                showResult(
                    "⌂ Виконано: головний екран"
                )
            }

            normalized.contains("прокрути вниз") ||
                    normalized.contains("гортай вниз") ||
                    normalized.contains("скроль вниз") -> {

                val result =
                    service.executeAction(
                        """
                        {
                            "action": "SCROLL_FORWARD",
                            "value": ""
                        }
                        """.trimIndent()
                    )

                showResult(result)
            }

            normalized.contains("прокрути вгору") ||
                    normalized.contains("гортай вгору") ||
                    normalized.contains("скроль вгору") -> {

                val result =
                    service.executeAction(
                        """
                        {
                            "action": "SCROLL_BACKWARD",
                            "value": ""
                        }
                        """.trimIndent()
                    )

                showResult(result)
            }

            normalized.startsWith("натисни ") -> {

                val target =
                    command
                        .substringAfter(
                            "натисни ",
                            ""
                        )
                        .trim()

                clickElement(
                    service,
                    target
                )
            }

            normalized.startsWith("відкрий ") -> {

                val target =
                    command
                        .substringAfter(
                            "відкрий ",
                            ""
                        )
                        .trim()

                clickElement(
                    service,
                    target
                )
            }

            normalized.startsWith("введи ") -> {

                val text =
                    command
                        .substringAfter(
                            "введи ",
                            ""
                        )
                        .trim()

                inputText(
                    service,
                    text
                )
            }

            normalized.startsWith("напиши ") -> {

                val text =
                    command
                        .substringAfter(
                            "напиши ",
                            ""
                        )
                        .trim()

                inputText(
                    service,
                    text
                )
            }

            normalized == "онови екран" ||
                    normalized == "оновити екран" -> {

                updateScreen()

                showResult(
                    "🔄 Екран оновлено"
                )
            }

            else -> {

                showResult(
                    """
                    ❓ Не знаю цю команду.

                    Спробуй:
                    • назад
                    • додому
                    • прокрути вниз
                    • прокрути вгору
                    • натисни Налаштування
                    • введи Сергій
                    """.trimIndent()
                )
            }
        }
    }

    private fun clickElement(
        service: AIAccessibilityService,
        text: String
    ) {

        if (text.isEmpty()) {

            showResult(
                "❌ Не вказано, що натиснути"
            )

            return
        }

        val json =
            """
            {
                "action": "CLICK_TEXT",
                "value": ${quoteJson(text)}
            }
            """.trimIndent()

        val result =
            service.executeAction(json)

        showResult(result)
    }

    private fun inputText(
        service: AIAccessibilityService,
        text: String
    ) {

        if (text.isEmpty()) {

            showResult(
                "❌ Немає тексту для введення"
            )

            return
        }

        val json =
            """
            {
                "action": "INPUT_TEXT",
                "value": ${quoteJson(text)}
            }
            """.trimIndent()

        val result =
            service.executeAction(json)

        showResult(result)
    }

    private fun quoteJson(
        value: String
    ): String {

        return "\"" +
                value
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r") +
                "\""
    }

    private fun showResult(
        text: String
    ) {

        binding.aiResultText.text =
            text

        updateScreen()
    }

    private fun updateScreen() {

        val connected =
            AIAccessibilityService.serviceConnected

        val events =
            AIAccessibilityService.eventCount

        binding.statusText.text =
            if (connected) {
                "🟢 SERVICE CONNECTED"
            } else {
                "🔴 SERVICE NOT CONNECTED"
            }

        binding.eventsText.text =
            "EVENTS: $events"

        val screen =
            AIAccessibilityService.latestScreen

        binding.screenText.text =
            if (screen.isBlank()) {

                "SCREEN DATA NOT AVAILABLE"

            } else {

                "🟢 SCREEN DATA AVAILABLE\n\n$screen"
            }
    }

    override fun onDestroy() {

        handler.removeCallbacks(
            screenUpdater
        )

        _binding = null

        super.onDestroy()
    }
}
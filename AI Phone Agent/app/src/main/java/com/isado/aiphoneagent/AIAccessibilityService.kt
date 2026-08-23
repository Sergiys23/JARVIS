package com.isado.aiphoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

class AIAccessibilityService : AccessibilityService() {

    companion object {

        private const val TAG = "AI_PHONE_AGENT"

        @Volatile
        var instance: AIAccessibilityService? = null

        @Volatile
        var serviceConnected = false

        @Volatile
        var eventCount = 0

        @Volatile
        var latestScreen = ""

        private var lastScreen = ""
    }

    override fun onServiceConnected() {

        super.onServiceConnected()

        instance = this
        serviceConnected = true

        val info = serviceInfo

        info.flags =
            info.flags or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS

        info.eventTypes =
            AccessibilityEvent.TYPES_ALL_MASK

        serviceInfo = info

        Log.d(TAG, "SERVICE CONNECTED")
    }

    override fun onAccessibilityEvent(
        event: AccessibilityEvent?
    ) {

        if (event == null) {
            return
        }

        eventCount++

        val root = rootInActiveWindow
            ?: return

        try {

            val screen = buildScreenTree(root)

            if (screen != lastScreen) {

                lastScreen = screen
                latestScreen = screen

                Log.d(TAG, "SCREEN UPDATED")
            }

        } catch (e: Exception) {

            Log.e(TAG, "SCREEN ERROR", e)

        } finally {

            root.recycle()
        }
    }

    private fun buildScreenTree(
        root: AccessibilityNodeInfo
    ): String {

        val builder = StringBuilder()

        builder
            .append("ROOT: ")
            .append(
                root.className?.toString() ?: "UNKNOWN"
            )
            .append("\n\n")

        printNode(
            root,
            0,
            builder
        )

        return builder.toString()
    }

    private fun printNode(
        node: AccessibilityNodeInfo,
        level: Int,
        builder: StringBuilder
    ) {

        if (level > 10) {
            return
        }

        val indent =
            "  ".repeat(level)

        val className =
            node.className?.toString() ?: ""

        val text =
            node.text?.toString()?.trim() ?: ""

        val description =
            node.contentDescription
                ?.toString()
                ?.trim()
                ?: ""

        val id =
            node.viewIdResourceName ?: ""

        if (
            text.isNotEmpty() ||
            description.isNotEmpty() ||
            node.isClickable ||
            node.isEditable
        ) {

            builder
                .append(indent)
                .append("CLASS=")
                .append(className)

            if (text.isNotEmpty()) {

                builder
                    .append(" | TEXT=")
                    .append(text)
            }

            if (description.isNotEmpty()) {

                builder
                    .append(" | DESC=")
                    .append(description)
            }

            if (id.isNotEmpty()) {

                builder
                    .append(" | ID=")
                    .append(id)
            }

            if (node.isClickable) {

                builder.append(" | CLICKABLE")
            }

            if (node.isEditable) {

                builder.append(" | EDITABLE")
            }

            builder.append("\n")
        }

        for (i in 0 until node.childCount) {

            val child =
                node.getChild(i)

            if (child != null) {

                try {

                    printNode(
                        child,
                        level + 1,
                        builder
                    )

                } finally {

                    child.recycle()
                }
            }
        }
    }

    fun executeAction(
        json: String
    ): String {

        return try {

            val obj =
                JSONObject(json)

            val action =
                obj.optString("action")
                    .uppercase()

            val value =
                obj.optString("value")

            when (action) {

                "BACK" -> {

                    performGlobalAction(
                        GLOBAL_ACTION_BACK
                    )

                    "BACK executed"
                }

                "HOME" -> {

                    performGlobalAction(
                        GLOBAL_ACTION_HOME
                    )

                    "HOME executed"
                }

                "SCROLL_FORWARD" -> {

                    scrollScreen(true)

                    "SCROLL_FORWARD executed"
                }

                "SCROLL_BACKWARD" -> {

                    scrollScreen(false)

                    "SCROLL_BACKWARD executed"
                }

                "CLICK_TEXT" -> {

                    clickText(value)
                }

                "INPUT_TEXT" -> {

                    inputText(value)
                }

                else -> {

                    "Unknown action: $action"
                }
            }

        } catch (e: Exception) {

            Log.e(
                TAG,
                "ACTION ERROR",
                e
            )

            "ACTION ERROR: ${e.message}"
        }
    }

    private fun clickText(
        target: String
    ): String {

        val root =
            rootInActiveWindow
                ?: return "ROOT unavailable"

        try {

            val node =
                findTextNode(
                    root,
                    target
                )

            if (node == null) {

                return "Element not found: $target"
            }

            try {

                val success =
                    node.performAction(
                        AccessibilityNodeInfo.ACTION_CLICK
                    )

                return if (success) {

                    "CLICK executed: $target"

                } else {

                    "CLICK failed: $target"
                }

            } finally {

                node.recycle()
            }

        } finally {

            root.recycle()
        }
    }

    private fun inputText(
        value: String
    ): String {

        val root =
            rootInActiveWindow
                ?: return "ROOT unavailable"

        try {

            val node =
                findEditableNode(root)

            if (node == null) {

                return "Editable field not found"
            }

            try {

                val args = Bundle()

                args.putCharSequence(
                    AccessibilityNodeInfo
                        .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    value
                )

                val success =
                    node.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        args
                    )

                return if (success) {

                    "INPUT executed"

                } else {

                    "INPUT failed"
                }

            } finally {

                node.recycle()
            }

        } finally {

            root.recycle()
        }
    }

    private fun scrollScreen(
        forward: Boolean
    ) {

        val root =
            rootInActiveWindow
                ?: return

        try {

            val node =
                findScrollableNode(root)

            if (node != null) {

                try {

                    if (forward) {

                        node.performAction(
                            AccessibilityNodeInfo
                                .ACTION_SCROLL_FORWARD
                        )

                    } else {

                        node.performAction(
                            AccessibilityNodeInfo
                                .ACTION_SCROLL_BACKWARD
                        )
                    }

                } finally {

                    node.recycle()
                }
            }

        } finally {

            root.recycle()
        }
    }

    private fun findTextNode(
        node: AccessibilityNodeInfo,
        target: String
    ): AccessibilityNodeInfo? {

        val wanted =
            target
                .trim()
                .lowercase()

        val text =
            node.text
                ?.toString()
                ?.trim()
                ?.lowercase()
                ?: ""

        val description =
            node.contentDescription
                ?.toString()
                ?.trim()
                ?.lowercase()
                ?: ""

        val matches =
            text == wanted ||
                    description == wanted ||
                    text.contains(wanted) ||
                    description.contains(wanted)

        if (
            matches &&
            (
                node.isClickable ||
                        node.childCount == 0
            )
        ) {

            return node
        }

        for (i in 0 until node.childCount) {

            val child =
                node.getChild(i)

            if (child != null) {

                val result =
                    findTextNode(
                        child,
                        target
                    )

                if (result != null) {

                    return result
                }

                child.recycle()
            }
        }

        return null
    }

    private fun findEditableNode(
        node: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {

        if (node.isEditable) {

            return node
        }

        for (i in 0 until node.childCount) {

            val child =
                node.getChild(i)

            if (child != null) {

                val result =
                    findEditableNode(child)

                if (result != null) {

                    return result
                }

                child.recycle()
            }
        }

        return null
    }

    private fun findScrollableNode(
        node: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {

        if (node.isScrollable) {

            return node
        }

        for (i in 0 until node.childCount) {

            val child =
                node.getChild(i)

            if (child != null) {

                val result =
                    findScrollableNode(child)

                if (result != null) {

                    return result
                }

                child.recycle()
            }
        }

        return null
    }

    override fun onInterrupt() {

        serviceConnected = false

        Log.d(
            TAG,
            "SERVICE INTERRUPTED"
        )
    }

    override fun onDestroy() {

        serviceConnected = false

        if (instance === this) {

            instance = null
        }

        super.onDestroy()
    }
}
package com.iutraderai.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

/**
 * Reads visible numeric labels exposed by the trading app through Android
 * Accessibility. It does not infer prices from pixels and does not send orders.
 */
class TradeAccessibilityService : AccessibilityService() {
    data class PriceSample(val value: Double, val y: Int, val x: Int, val at: Long)

    companion object {
        @Volatile private var samples: List<PriceSample> = emptyList()
        @Volatile private var lastScanAt = 0L

        private fun parsePrice(raw: String): Double? {
            var s = raw.replace("\u00A0", "").replace(" ", "")
                .replace(Regex("[^0-9,.]"), "")
            if (s.isEmpty() || (',' !in s && '.' !in s)) return null
            val comma = s.lastIndexOf(',')
            val dot = s.lastIndexOf('.')
            s = when {
                comma >= 0 && dot >= 0 -> {
                    val decimal = if (comma > dot) ',' else '.'
                    val grouping = if (decimal == ',') '.' else ','
                    s.replace(grouping.toString(), "").replace(decimal, '.')
                }
                comma >= 0 -> s.replace(',', '.')
                else -> s
            }
            if (s.count { it == '.' } > 1) return null
            val decimals = s.substringAfter('.', "").length
            if (decimals !in 2..8) return null
            return s.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
        }

        /** Returns only a visible text quote newer than notBeforeElapsedMs. */
        fun readPriceQuote(priceLineY: Int, nowElapsedMs: Long, notBeforeElapsedMs: Long): Double? {
            val fresh = samples.filter {
                it.at >= notBeforeElapsedMs && nowElapsedMs - it.at in 0..1500L
            }
            if (fresh.isEmpty()) return null
            val best = fresh.minWithOrNull(
                compareBy<PriceSample> { abs(it.y - priceLineY) }
                    .thenByDescending { it.x }
            ) ?: return null
            if (abs(best.y - priceLineY) > 220) return null
            return best.value
        }
    }

    override fun onServiceConnected() {
        serviceInfo = serviceInfo?.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            notificationTimeout = 80
        }
        scanActiveWindow()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastScanAt < 100L) return
        scanActiveWindow()
    }

    private fun scanActiveWindow() {
        val now = SystemClock.elapsedRealtime()
        lastScanAt = now
        val root = rootInActiveWindow ?: return
        val found = ArrayList<PriceSample>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 600) {
            val node = stack.removeLast()
            visited++
            val text = node.text?.toString().orEmpty()
            val description = node.contentDescription?.toString().orEmpty()
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.isEmpty) {
                val value = parsePrice(text) ?: parsePrice(description)
                if (value != null) found.add(PriceSample(value, bounds.centerY(), bounds.centerX(), now))
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(stack::add)
            }
        }
        samples = found
    }

    override fun onInterrupt() = Unit
}

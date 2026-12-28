package com.iutraderai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Background diagnostics. Only bounded technical counters/status values are sent.
 * Screen pixels, screenshots, account data, URLs, credentials and user identifiers
 * are intentionally excluded.
 */
object DiagnosticEngine {
    private const val PREFS = "iu_diagnostics"
    private const val QUEUE = "pending_events"
    private const val MAX_QUEUE = 120

    }
    private val lock = Any()

    fun record(
        context: Context,
        stage: String,
        severity: String = "info",
        frameWidth: Int? = null,
        frameHeight: Int? = null,
        frameCount: Long? = null,
        sampledPixels: Int? = null,
        candlesFound: Int? = null,
        activeColumns: Int? = null,
        regionWidth: Int? = null,
        regionHeight: Int? = null,
        elapsedMs: Long? = null,
        signal: String? = null,
        trend: String? = null,
        confirmation: String? = null,
        errorType: String? = null,
        errorCode: String? = null,
        timeframe: String? = null,
        calibrationSuccess: Boolean? = null,
        forceFlush: Boolean = false
    ) {
        val app = context.applicationContext
        val event = JSONObject().apply {
            put("eventId", UUID.randomUUID().toString())
            put("timestamp", System.currentTimeMillis())
            put("stage", stage.take(40))
            put("severity", severity.takeIf { it in setOf("info", "warning", "error") } ?: "info")
            frameWidth?.let { put("frameWidth", it.coerceIn(0, 20000)) }
            frameHeight?.let { put("frameHeight", it.coerceIn(0, 20000)) }
            frameCount?.let { put("frameCount", it.coerceAtLeast(0)) }
            sampledPixels?.let { put("sampledPixels", it.coerceAtLeast(0)) }
            candlesFound?.let { put("candlesFound", it.coerceIn(0, 1000)) }
            activeColumns?.let { put("activeColumns", it.coerceIn(0, 20000)) }
            regionWidth?.let { put("regionWidth", it.coerceIn(0, 20000)) }
            regionHeight?.let { put("regionHeight", it.coerceIn(0, 20000)) }
            elapsedMs?.let { put("elapsedMs", it.coerceAtLeast(0)) }
            signal?.let { put("signal", it.take(32)) }
            trend?.let { put("trend", it.take(48)) }
            confirmation?.let { put("confirmation", it.take(120)) }
            errorType?.let { put("errorType", it.take(80)) }
            errorCode?.let { put("errorCode", it.take(80)) }
            timeframe?.let { put("timeframe", it.take(24)) }
            calibrationSuccess?.let { put("calibrationSuccess", it) }
        }
        synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val queue = try { JSONArray(prefs.getString(QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
            queue.put(event)
            while (queue.length() > MAX_QUEUE) queue.remove(0)
            prefs.edit().putString(QUEUE, queue.toString()).apply()
        }
    }

    // Registros técnicos permanecem no aparelho; nenhum dado é transmitido.
    fun flush(context: Context) = Unit

}

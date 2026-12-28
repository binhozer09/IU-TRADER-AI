package com.iutraderai

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Local-only technical diagnostics. No data is sent over the network.
 */
object DiagnosticEngine {
    private const val PREFS = "iu_diagnostics"
    private const val QUEUE = "pending_events"
    private const val MAX_QUEUE = 500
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
        message: String? = null,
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
            message?.let { put("message", it.take(3000)) }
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

    fun generateReport(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val queue = try { JSONArray(prefs.getString(QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
        val out = StringBuilder()
        out.append("IU TRADER AI — RELATÓRIO DE LOGS\n")
        out.append("Versão: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        out.append("Android: ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append("\n")
        out.append("Aparelho: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n")
        out.append("Gerado em: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())).append("\n")
        out.append("Eventos armazenados: ").append(queue.length()).append("\n")
        out.append("Rede: desativada; logs armazenados somente neste aparelho.\n")
        out.append("==================================================\n")
        val formatter = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
        for (i in 0 until queue.length()) {
            val e = queue.optJSONObject(i) ?: continue
            out.append("\n[").append(formatter.format(java.util.Date(e.optLong("timestamp")))).append("] ")
            out.append(e.optString("severity", "info").uppercase(java.util.Locale.ROOT))
                .append(" | ").append(e.optString("stage", "evento"))
            val fields = listOf(
                "frameCount" to "quadro", "frameWidth" to "largura", "frameHeight" to "altura",
                "sampledPixels" to "pixels", "candlesFound" to "candles", "activeColumns" to "colunas",
                "regionWidth" to "regiaoL", "regionHeight" to "regiaoA", "elapsedMs" to "intervaloMs",
                "timeframe" to "periodo", "trend" to "tendencia", "signal" to "sinal",
                "confirmation" to "confirmacao", "errorType" to "erro", "errorCode" to "codigoErro", "message" to "detalhes",
                "calibrationSuccess" to "calibragemOK"
            )
            for ((key, label) in fields) if (e.has(key)) {
                out.append(" | ").append(label).append("=").append(e.opt(key))
            }
            out.append("\n")
        }
        if (queue.length() == 0) out.append("\nNenhum evento registrado ainda.\n")
        return out.toString()
    }

    // Registros técnicos permanecem no aparelho; nenhum dado é transmitido.
    fun flush(context: Context) = Unit

}

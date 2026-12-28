package com.iutraderai

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background diagnostics. Only bounded technical counters/status values are sent.
 * Screen pixels, screenshots, account data, URLs, credentials and user identifiers
 * are intentionally excluded.
 */
object DiagnosticEngine {
    private const val PREFS = "iu_diagnostics"
    private const val QUEUE = "pending_events"
    private const val LAST_FLUSH = "last_flush_elapsed"
    private const val MAX_QUEUE = 120
    private const val BATCH_SIZE = 20
    private const val FLUSH_INTERVAL_MS = 30_000L
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 5_000

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "IUTraderDiagnostics").apply { isDaemon = true }
    }
    private val sending = AtomicBoolean(false)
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
            val last = prefs.getLong(LAST_FLUSH, 0L)
            if (forceFlush || queue.length() >= BATCH_SIZE ||
                (queue.length() > 0 && SystemClock.elapsedRealtime() - last >= FLUSH_INTERVAL_MS)) {
                flush(app)
            }
        }
    }

    fun flush(context: Context) {
        val app = context.applicationContext
        if (!sending.compareAndSet(false, true)) return
        val snapshot: JSONArray
        synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            snapshot = try { JSONArray(prefs.getString(QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
            if (snapshot.length() == 0) {
                sending.set(false)
                return
            }
            prefs.edit().putLong(LAST_FLUSH, SystemClock.elapsedRealtime()).apply()
        }
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                val endpoint = BuildConfig.CLOUD_API_URL.trim()
                    .removeSuffix("/").let {
                        if (it.endsWith("/analyze")) it.removeSuffix("/analyze") + "/diagnostics"
                        else it.substringBeforeLast("/") + "/diagnostics"
                    }
                if (!endpoint.startsWith("https://")) return@execute
                val payload = JSONObject().apply {
                    put("schema", "iu-trader-diagnostics-v1")
                    put("appVersion", BuildConfig.VERSION_NAME)
                    put("events", snapshot)
                }
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                }
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(payload.toString()) }
                if (connection.responseCode in 200..299) {
                    synchronized(lock) {
                        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        val current = try { JSONArray(prefs.getString(QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
                        val sentIds = (0 until snapshot.length()).mapNotNull {
                            snapshot.optJSONObject(it)?.optString("eventId")
                        }.toSet()
                        val remaining = JSONArray()
                        for (i in 0 until current.length()) {
                            val item = current.optJSONObject(i) ?: continue
                            if (item.optString("eventId") !in sentIds) remaining.put(item)
                        }
                        prefs.edit().putString(QUEUE, remaining.toString()).apply()
                    }
                }
            } catch (_: Exception) {
                // Keep events locally and retry on a later capture event.
            } finally {
                connection?.disconnect()
                sending.set(false)
            }
        }
    }
}

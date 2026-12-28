package com.iutraderai

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Online assistance is strictly optional. Local technical analysis remains the source
 * of the live signal; the cloud can only return a secondary validation note.
 * No screenshots, account data, credentials or personally identifying data are sent.
 */
object CloudAssistEngine {
    const val ACTION_CLOUD_STATUS = "com.iutraderai.CLOUD_STATUS"
    const val EXTRA_CLOUD_STATUS = "cloud_status"
    const val EXTRA_CLOUD_NOTE = "cloud_note"

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "IUTraderCloudAssist").apply { isDaemon = true }
    }
    private val lastRequestAt = AtomicLong(0L)
    private const val MIN_REQUEST_INTERVAL_MS = 15_000L
    private const val CONNECT_TIMEOUT_MS = 3_000
    private const val READ_TIMEOUT_MS = 3_000

    fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun status(context: Context): String {
        val endpoint = BuildConfig.CLOUD_API_URL.trim()
        return when {
            endpoint.isBlank() -> "IA online: aguardando configuração do servidor; análise local ativa."
            !isOnline(context) -> "IA online: sem conexão; análise local ativa."
            else -> context.getSharedPreferences("cloud_assist", Context.MODE_PRIVATE)
                .getString("status", "IA online: pronta para complementar a análise.")
                ?: "IA online: pronta para complementar a análise."
        }
    }

    /** Queues a compact feature summary; never waits on the network on the capture thread. */
    fun request(context: Context, candles: List<TechnicalAnalysisEngine.Candle>,
                result: TechnicalAnalysisEngine.Result) {
        val app = context.applicationContext
        // O endpoint quantitativo exige 35 candles; não envie amostras menores
        // nem transforme uma rejeição HTTP 422 em aparente falha da análise local.
        if (candles.size < 35) {
            saveAndBroadcast(app, "IA online aguardando 35 candles para validação complementar.",
                "Análise técnica local continua ativa com ${candles.size} candles.")
            return
        }
        val endpoint = BuildConfig.CLOUD_API_URL.trim()
        if (endpoint.isBlank()) {
            saveAndBroadcast(app, "IA online não configurada; análise local ativa.",
                "Configure IU_TRADER_API_URL para habilitar a validação remota.")
            return
        }
        if (!endpoint.startsWith("https://", ignoreCase = true)) {
            saveAndBroadcast(app, "IA online desativada: servidor HTTPS obrigatório.",
                "A análise local continua funcionando.")
            return
        }
        if (!isOnline(app)) {
            saveAndBroadcast(app, "Sem internet; análise local ativa.",
                "A validação online será retomada quando houver conexão.")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val previous = lastRequestAt.get()
        if (now - previous < MIN_REQUEST_INTERVAL_MS || !lastRequestAt.compareAndSet(previous, now)) return

        val recent = candles.takeLast(60)
        val payload = JSONObject().apply {
            put("schema", "iu-trader-features-v1")
            put("source", "visual_estimate")
            put("timeframe", MarketResearchEngine.calibration(app).timeframe)
            put("localSignal", result.signal)
            put("localTrend", result.trend)
            put("localConfirmation", result.confirmation)
            put("rsi", result.rsi)
            put("candles", JSONArray().apply {
                recent.forEach { c -> put(JSONObject().apply {
                    put("open", c.open); put("high", c.high); put("low", c.low); put("close", c.close)
                    put("body", c.body); put("upperWick", c.upperWick); put("lowerWick", c.lowerWick)
                }) }
            })
        }
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                }
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = connection.responseCode
                if (code !in 200..299) {
                    saveAndBroadcast(app, "Servidor online indisponível (HTTP $code).",
                        "Sinal local preservado; nenhuma operação foi executada.")
                    return@execute
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(32_000) }
                val response = JSONObject(body)
                val note = response.optString("note").take(240).ifBlank {
                    "Servidor recebeu os indicadores; nenhuma confirmação remota foi fornecida."
                }
                // The remote service cannot replace or create CALL/PUT signals.
                val label = if (response.optBoolean("validated", false))
                    "IA online: validação complementar recebida."
                else "IA online: resposta recebida; sem validação complementar."
                saveAndBroadcast(app, label, note)
            } catch (e: Exception) {
                saveAndBroadcast(app, "IA online indisponível; análise local ativa.",
                    e.javaClass.simpleName + ": " + (e.message ?: "falha de conexão").take(180))
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun saveAndBroadcast(context: Context, status: String, note: String) {
        context.getSharedPreferences("cloud_assist", Context.MODE_PRIVATE).edit()
            .putString("status", status).putString("note", note).putLong("updated_at", System.currentTimeMillis())
            .apply()
        context.sendBroadcast(Intent(ACTION_CLOUD_STATUS).setPackage(context.packageName)
            .putExtra(EXTRA_CLOUD_STATUS, status).putExtra(EXTRA_CLOUD_NOTE, note))
    }
}

package com.iutraderai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder

class ScreenCaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        const val ACTION_FRAME_STATUS = "com.iutraderai.FRAME_STATUS"
        const val ACTION_AUTO_CALIBRATE = "com.iutraderai.AUTO_CALIBRATE"
        const val EXTRA_FRAME_STATUS = "frame_status"
        const val EXTRA_SIGNAL = "frame_signal"
        const val EXTRA_TREND = "frame_trend"
        const val EXTRA_CONFIRMATION = "frame_confirmation"
        const val EXTRA_DETAIL = "frame_detail"
        const val EXTRA_FRAME_COUNT = "frame_count"
        const val EXTRA_PREVIEW_JPEG = "capture_preview_jpeg"
        const val ACTION_CAPTURE_STOPPED = "com.iutraderai.CAPTURE_STOPPED"
        private const val CHANNEL_ID = "iu_trader_capture"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var frameCount = 0L
    private var lastAnalysisAt = 0L
    private var lastPreviewAt = 0L
    private var autoCalibrationRequested = false
    private var lastFrameReceivedAt = 0L
    private var lastStallReportedAt = 0L
    private val captureWatchdog = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.elapsedRealtime()
            val gap = if (lastFrameReceivedAt == 0L) now else now - lastFrameReceivedAt
            if (gap >= 8_000L && now - lastStallReportedAt >= 30_000L) {
                lastStallReportedAt = now
                DiagnosticEngine.record(this@ScreenCaptureService, "capture_frame_timeout", "error",
                    frameCount = frameCount, elapsedMs = gap, errorType = "NO_FRAME_CALLBACK",
                    errorCode = "CAPTURE_STALLED", forceFlush = true)
            }
            workerHandler?.postDelayed(this, 5_000L)
        }
    }
    // Reanalisa cada novo quadro em aproximadamente 2,5 atualizações por segundo.
    private val analysisIntervalMs = 400L
    private val previewIntervalMs = 900L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("IU TRADER AI")
            .setContentText("Captura de tela autorizada está ativa.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(7, notification)

        if (intent?.action == ACTION_AUTO_CALIBRATE) autoCalibrationRequested = true
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            (intent?.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent)
        }
        if (resultCode != 0 && data != null && projection == null) {
            try {
                startCapture(resultCode, data)
            } catch (error: Exception) {
                DiagnosticEngine.record(this, "capture_start_failed", "error",
                    errorType = error.javaClass.simpleName, errorCode = "MEDIA_PROJECTION_START_FAILED",
                    message = error.stackTraceToString(), forceFlush = true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        DiagnosticEngine.record(this, "capture_started", timeframe = MarketResearchEngine.calibration(this).timeframe, forceFlush = true)
        worker = HandlerThread("IUTraderFrameReader").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        lastFrameReceivedAt = android.os.SystemClock.elapsedRealtime()
        workerHandler?.postDelayed(captureWatchdog, 5_000L)

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                DiagnosticEngine.record(this@ScreenCaptureService, "media_projection_stopped", "warning",
                    frameCount = frameCount, errorCode = "MEDIA_PROJECTION_STOP_CALLBACK", forceFlush = true)
                display?.release()
                display = null
                stopSelf()
            }
        }, workerHandler)

        val metrics = resources.displayMetrics
        imageReader = ImageReader.newInstance(
            metrics.widthPixels, metrics.heightPixels, android.graphics.PixelFormat.RGBA_8888, 3
        )
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            val captureNow = android.os.SystemClock.elapsedRealtime()
            val frameGap = if (lastFrameReceivedAt == 0L) 0L else captureNow - lastFrameReceivedAt
            lastFrameReceivedAt = captureNow
            if (captureNow - lastAnalysisAt < analysisIntervalMs) {
                image.close()
                return@setOnImageAvailableListener
            }
            lastAnalysisAt = captureNow
            try {
                val calibrationMessage = if (autoCalibrationRequested) {
                    autoCalibrationRequested = false
                    runCatching { MarketFrameAnalyzer.autoCalibrate(image, this@ScreenCaptureService) }
                        .getOrElse { "Calibragem automática falhou: " + it.javaClass.simpleName + ": " + (it.message ?: "erro") }
                } else null
                var analyzerException: Exception? = null
                val info = try {
                    MarketFrameAnalyzer.inspect(image, this@ScreenCaptureService)
                } catch (error: Exception) {
                    analyzerException = error
                    MarketFrameAnalyzer.FrameInfo(image.width,image.height,0,0,"AGUARDANDO",
                        "Em avaliação","Falha: ${error.javaClass.simpleName}",
                        "Erro ao processar pixels: ${error.message ?: "sem detalhes"}. Refaça a calibragem e capture novamente.")
                }
                frameCount++
                val diagnosticDetail = info?.detail.orEmpty()
                val candleCount = Regex("Leitura visual: (\\d+) candles").find(diagnosticDetail)?.groupValues?.getOrNull(1)?.toIntOrNull()
                val activeCount = Regex("(\\d+) colunas coloridas").find(diagnosticDetail)?.groupValues?.getOrNull(1)?.toIntOrNull()
                val region = Regex("área (\\d+)×(\\d+)").find(diagnosticDetail)
                val analysisFailed = analyzerException != null || info == null || info.confirmation.contains("falha", true) || info.confirmation.contains("inválid", true)
                if (frameCount % 5L == 0L || analysisFailed || calibrationMessage != null) {
                    DiagnosticEngine.record(this@ScreenCaptureService,
                        if (analysisFailed) "frame_analysis_error" else "frame_analysis",
                        if (analysisFailed) "warning" else "info",
                        frameWidth = image.width, frameHeight = image.height, frameCount = frameCount,
                        sampledPixels = info?.sampledPixels, candlesFound = candleCount,
                        activeColumns = activeCount, regionWidth = region?.groupValues?.getOrNull(1)?.toIntOrNull(),
                        regionHeight = region?.groupValues?.getOrNull(2)?.toIntOrNull(), elapsedMs = frameGap,
                        signal = info?.signal ?: "AGUARDANDO", trend = info?.trend ?: "Em avaliação",
                        confirmation = info?.confirmation ?: "ANALYZER_RETURNED_NULL",
                        errorType = analyzerException?.javaClass?.simpleName ?: if (analysisFailed) "FRAME_ANALYSIS" else null,
                        errorCode = if (analyzerException != null) "ANALYZER_EXCEPTION" else if (analysisFailed) "INSUFFICIENT_OR_INVALID_FRAME" else null,
                        message = listOfNotNull(diagnosticDetail.takeIf { it.isNotBlank() },
                            analyzerException?.stackTraceToString(), calibrationMessage)
                            .joinToString("\n").takeIf { it.isNotBlank() }?.take(3000),
                        timeframe = MarketResearchEngine.calibration(this@ScreenCaptureService).timeframe,
                        calibrationSuccess = calibrationMessage?.contains("concluída", true))
                }
                val now = android.os.SystemClock.elapsedRealtime()
                run {
                    val update = Intent(ACTION_FRAME_STATUS).setPackage(packageName)
                    val signal = info?.signal ?: "AGUARDANDO"
                    val trend = info?.trend ?: "Em avaliação"
                    val confirmation = info?.confirmation ?: "Falha na leitura do quadro"
                    val detail = listOfNotNull(calibrationMessage, info?.detail
                        ?: "A imagem chegou, mas o analisador não conseguiu processar este quadro. Verifique a área calibrada e tente novamente.").joinToString("\n")
                    // Protocolo estruturado: a interface não precisa interpretar texto multilinha.
                    val status = "CAPTURA ATIVA • $frameCount quadros\n" +
                        (info?.width ?: image.width) + " × " + (info?.height ?: image.height) + "\n" +
                        signal + "\n" + trend + " • " + confirmation + "\n" + detail
                    update.putExtra(EXTRA_FRAME_STATUS, status)
                    update.putExtra(EXTRA_SIGNAL, signal)
                    update.putExtra(EXTRA_TREND, trend)
                    update.putExtra(EXTRA_CONFIRMATION, confirmation)
                    update.putExtra(EXTRA_DETAIL, detail)
                    update.putExtra(EXTRA_FRAME_COUNT, frameCount)
                    if (now - lastPreviewAt >= previewIntervalMs) {
                        lastPreviewAt = now
                        createPreviewJpeg(image)?.let { update.putExtra(EXTRA_PREVIEW_JPEG, it) }
                    }
                    getSharedPreferences("latest_frame_status", MODE_PRIVATE).edit()
                        .putString(EXTRA_FRAME_STATUS,status).putString(EXTRA_SIGNAL,signal)
                        .putString(EXTRA_TREND,trend).putString(EXTRA_CONFIRMATION,confirmation)
                        .putString(EXTRA_DETAIL,detail).putLong(EXTRA_FRAME_COUNT,frameCount).apply()
                    sendBroadcast(update)
                }
            } finally {
                image.close()
            }
        }, workerHandler)

        getSharedPreferences("capture_runtime", MODE_PRIVATE).edit().putBoolean("running", true).apply()
        display = projection?.createVirtualDisplay(
            "IUTraderScreen", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, workerHandler
        )
        if (display == null) DiagnosticEngine.record(this, "virtual_display_failed", "error",
            errorType = "VIRTUAL_DISPLAY_NULL", errorCode = "CREATE_VIRTUAL_DISPLAY_FAILED", forceFlush = true)
    }

    private fun createPreviewJpeg(image: android.media.Image): ByteArray? {
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride < image.width * pixelStride) return null
            val paddedWidth = rowStride / pixelStride
            val buffer = plane.buffer.duplicate()
            val padded = android.graphics.Bitmap.createBitmap(paddedWidth, image.height, android.graphics.Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(buffer)
            val cropped = android.graphics.Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            if (cropped !== padded) padded.recycle()
            val targetHeight = (96f * image.height / image.width).toInt().coerceAtLeast(1)
            val thumbnail = android.graphics.Bitmap.createScaledBitmap(cropped, 96, targetHeight, true)
            if (thumbnail !== cropped) cropped.recycle()
            val output = java.io.ByteArrayOutputStream()
            thumbnail.compress(android.graphics.Bitmap.CompressFormat.JPEG, 48, output)
            thumbnail.recycle()
            output.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Captura IU TRADER AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        DiagnosticEngine.record(this, "capture_stopped", severity = "info", frameCount = frameCount, forceFlush = true)
        DiagnosticEngine.flush(this)
        getSharedPreferences("capture_runtime", MODE_PRIVATE).edit().putBoolean("running", false).apply()
        sendBroadcast(Intent(ACTION_CAPTURE_STOPPED).setPackage(packageName))
        workerHandler?.removeCallbacks(captureWatchdog)
        imageReader?.setOnImageAvailableListener(null, null)
        display?.release()
        imageReader?.close()
        projection?.stop()
        worker?.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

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
        const val EXTRA_FRAME_STATUS = "frame_status"
        const val EXTRA_SIGNAL = "frame_signal"
        const val EXTRA_TREND = "frame_trend"
        const val EXTRA_CONFIRMATION = "frame_confirmation"
        const val EXTRA_DETAIL = "frame_detail"
        const val EXTRA_FRAME_COUNT = "frame_count"
        private const val CHANNEL_ID = "iu_trader_capture"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var frameCount = 0L
    private var lastBroadcastAt = 0L
    private var lastAnalysisAt = 0L
    private val analysisIntervalMs = 850L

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

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            (intent?.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent)
        }
        if (resultCode != 0 && data != null && projection == null) startCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        worker = HandlerThread("IUTraderFrameReader").also { it.start() }
        workerHandler = Handler(worker!!.looper)

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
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
            if (captureNow - lastAnalysisAt < analysisIntervalMs) {
                image.close()
                return@setOnImageAvailableListener
            }
            lastAnalysisAt = captureNow
            try {
                val info = try {
                    MarketFrameAnalyzer.inspect(image, this@ScreenCaptureService)
                } catch (error: Exception) {
                    MarketFrameAnalyzer.FrameInfo(image.width,image.height,0,0,"AGUARDANDO",
                        "Em avaliação","Falha: ${error.javaClass.simpleName}",
                        "Erro ao processar pixels: ${error.message ?: "sem detalhes"}. Refaça a calibragem e capture novamente.")
                }
                frameCount++
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastBroadcastAt >= 700) {
                    lastBroadcastAt = now
                    val update = Intent(ACTION_FRAME_STATUS).setPackage(packageName)
                    val signal = info?.signal ?: "AGUARDANDO"
                    val trend = info?.trend ?: "Em avaliação"
                    val confirmation = info?.confirmation ?: "Falha na leitura do quadro"
                    val detail = info?.detail
                        ?: "A imagem chegou, mas o analisador não conseguiu processar este quadro. Verifique a área calibrada e tente novamente."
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

        display = projection?.createVirtualDisplay(
            "IUTraderScreen", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, workerHandler
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Captura IU TRADER AI", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        imageReader?.setOnImageAvailableListener(null, null)
        display?.release()
        imageReader?.close()
        projection?.stop()
        worker?.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

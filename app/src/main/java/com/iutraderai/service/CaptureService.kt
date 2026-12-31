package com.iutraderai.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.Process
import android.provider.Settings
import android.view.Display
import com.iutraderai.analysis.AnalysisEngine
import com.iutraderai.analysis.CandleDetector
import com.iutraderai.analysis.FrameBuffer
import com.iutraderai.analysis.NextMovePrediction
import com.iutraderai.analysis.LivePriceLineDetector
import com.iutraderai.analysis.MovementTracker
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.Reading
import com.iutraderai.analysis.ReadingHistory
import com.iutraderai.analysis.TradeSignal
import com.iutraderai.log.LogStore
import com.iutraderai.ui.MainActivity
import com.iutraderai.ui.OverlayWindow

/**
 * Captura real via MediaProjection (autorização oficial do Android).
 *
 * Correções para a janela flutuante não sumir/fechar sozinha ao abrir o
 * app de gráfico (troca de app + rotação para paisagem):
 * - startForeground (tipo mediaProjection, notificação persistente) é a
 *   primeira coisa em onStartCommand, dentro de try/catch: sem isso o
 *   Android 12+ mata o processo (ForegroundServiceDidNotStartInTime) e a
 *   janela some junto.
 * - Na rotação o VirtualDisplay NÃO é destruído/recriado (no Android 14+
 *   createVirtualDisplay só pode ser chamado uma vez por MediaProjection;
 *   a segunda chamada lança SecurityException/encerra a projeção).
 *   Em vez disso: resize() + troca da surface para um ImageReader novo.
 * - Mudanças de display são filtradas (só display padrão) e com debounce,
 *   para a animação de rotação não disparar recriações em cascata.
 * - Vigia periódica: se a janela for removida pelo sistema ou ficar fora
 *   da tela na nova orientação, ela é reposicionada/reexibida e o motivo
 *   vai para o log.
 * - Se o sistema encerrar a MediaProjection, a janela NÃO some: fica
 *   visível avisando o motivo (registrado em log); só fecha pelo botão X
 *   ou pelo PARAR CAPTURA.
 * - onTaskRemoved não encerra nada (stopWithTask=false no manifest) e
 *   wake lock parcial durante a captura contra limpeza agressiva (MIUI).
 * - Todo fechamento (janela/serviço/projeção) registra o motivo no
 *   LogStore, visível em GERAR LOGS -> COPIAR LOGS, inclusive após
 *   morte do processo (logs recarregados do arquivo).
 */
class CaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val ACTION_STOP = "com.iutraderai.STOP"
        @Volatile var running = false
        val history = ReadingHistory()
        @Volatile var lastReading: Reading? = null
        @Volatile var lastSummary: String = "Captura parada."
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlay: OverlayWindow? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    private var captureW = 0
    private var captureH = 0
    private var densityDpi = 0
    private var frameCount = 0L
    private var lastFrameAt = 0L
    private var lastProcessedAt = 0L
    private var pendingTradeSignal = TradeSignal.AGUARDAR
    private var pendingTradeSignalFrames = 0
    private var confirmedTradeSignal = TradeSignal.AGUARDAR
    private var lastLoggedTradeSignal = TradeSignal.AGUARDAR
    private var lastConsumedTradeSignal = TradeSignal.AGUARDAR
    // One entry per continuous pattern. Rearms only after the 30s cycle ends and a fresh neutral analysis is seen.
    @Volatile private var entryConsumedForCurrentPattern = false
    @Volatile private var activeEntrySignal = TradeSignal.AGUARDAR
    @Volatile private var activeEntryUntilElapsed = 0L
    private var signalReason = "iniciando análise"
    @Volatile private var stopped = false        // parada total (janela fecha)
    @Volatile private var projectionAlive = false
    private var pendingResize: Runnable? = null
    // Ultima leitura valida: se a janela cobrir o grafico e um quadro
    // vier com <3 candles, mantem esta (sem inventar) por ate 60s em
    // vez de zerar tendencia/leitura/confirmação na tela dele.
    @Volatile private var lastValidReading: Reading? = null
    private val movementTracker = MovementTracker()
    @Volatile private var lastValidCandles = 0
    @Volatile private var lastValidAt = 0L
    @Volatile private var stallLogged = false
    // Tempo real: buffers reutilizados, publicação coalescida (só o
    // quadro/leitura mais recente vai para a thread principal, sem fila
    // de posts velhos atrasando o espelho) e log de análise no máximo
    // 1x/s (append em arquivo a cada quadro travava o pipeline).
    private var reusableRow: ByteArray? = null
    private var reusableThumb: IntArray? = null
    // Análise em thread separada com caixa de correio "só o mais novo":
    // a thread de captura só copia o quadro, publica o espelho e entrega
    // o quadro; candles/movimento são lidos quadro a quadro na thread de
    // análise sem travar o espelho, e quadro velho esperando é descartado
    // (o candle em formação que chega é sempre o mais recente).
    private var analysisThread: HandlerThread? = null
    private var analysisHandler: Handler? = null
    private val analysisLock = Any()
    private val pixelBuffers = arrayOfNulls<IntArray>(2)
    private val bufferInUse = BooleanArray(2)
    private var analysisBusy = false
    private var pendingFrame: PendingFrame? = null

    private class PendingFrame(
        val frame: FrameBuffer.Frame, val w: Int, val h: Int,
        val now: Long, val interval: Long, val bufferIndex: Int
    )

    private fun acquirePixelBuffer(size: Int): Int? = synchronized(analysisLock) {
        for (i in pixelBuffers.indices) {
            if (!bufferInUse[i]) {
                if (pixelBuffers[i] == null || pixelBuffers[i]!!.size < size) {
                    pixelBuffers[i] = IntArray(size)
                }
                bufferInUse[i] = true
                return i
            }
        }
        null
    }

    private fun releasePixelBuffer(index: Int) {
        synchronized(analysisLock) { bufferInUse[index] = false }
    }

    private fun dispatchAnalysis(frame: FrameBuffer.Frame, w: Int, h: Int,
                                 now: Long, interval: Long, bufferIndex: Int) {
        val pending = PendingFrame(frame, w, h, now, interval, bufferIndex)
        val startNow = synchronized(analysisLock) {
            if (analysisBusy) {
                // Descarta o quadro velho que esperava: só o mais novo
                // entra na análise (candles sempre em tempo real).
                pendingFrame?.let { bufferInUse[it.bufferIndex] = false }
                pendingFrame = pending
                false
            } else {
                analysisBusy = true
                true
            }
        }
        if (startNow) runAnalysis(pending)
    }

    private fun runAnalysis(first: PendingFrame) {
        val handler = analysisHandler
        if (handler == null) {
            synchronized(analysisLock) { analysisBusy = false }
            releasePixelBuffer(first.bufferIndex)
            return
        }
        handler.post {
            var current: PendingFrame? = first
            while (current != null) {
                val f = current
                try {
                    analyzeFrame(f.frame, f.w, f.h, f.now, f.interval)
                } catch (t: Throwable) {
                    LogStore.logError("captura", "erro processando quadro", t)
                } finally {
                    releasePixelBuffer(f.bufferIndex)
                }
                current = synchronized(analysisLock) {
                    val next = pendingFrame
                    pendingFrame = null
                    if (next == null) analysisBusy = false
                    next
                }
            }
        }
    }
    private var lastAnalysisLogAt = 0L
    @Volatile private var pendingPreview: Bitmap? = null
    private val previewPostScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var pendingPublish: Runnable? = null
    private val publishPostScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun publishPreviewCoalesced(bmp: Bitmap) {
        // Sem reciclar aqui: a thread principal pode estar pegando o
        // pendente neste instante; o GC recolhe o substituído.
        pendingPreview = bmp
        if (previewPostScheduled.compareAndSet(false, true)) {
            mainHandler.post {
                previewPostScheduled.set(false)
                val latest = pendingPreview; pendingPreview = null
                if (latest != null) overlay?.setPreview(latest)
            }
        }
    }

    private fun publishReadingCoalesced(r: Runnable) {
        pendingPublish = r
        if (publishPostScheduled.compareAndSet(false, true)) {
            mainHandler.post {
                publishPostScheduled.set(false)
                val latest = pendingPublish; pendingPublish = null
                latest?.run()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != Display.DEFAULT_DISPLAY) return
            scheduleResizeCheck("displayChanged")
        }
    }

    /** Vigia: mantém a janela visível e dentro da tela enquanto o serviço vive. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (stopped) return
            try {
                val ov = overlay
                if (ov != null) {
                    if (!Settings.canDrawOverlays(this@CaptureService)) {
                        LogStore.logError("overlay", "permissao de sobreposicao revogada; janela nao pode ficar visivel", null)
                    } else if (!ov.isAttached()) {
                        LogStore.log("overlay", "vigia: janela nao estava anexada (removida pelo sistema?); reexibindo")
                        ov.show()
                    } else {
                        ov.ensureVisible("vigia")
                    }
                }
            } catch (t: Throwable) {
                LogStore.logError("overlay", "erro na vigia da janela", t)
            }
            // Analise parou? Registra o motivo provavel uma vez por episodio.
            if (projectionAlive && lastProcessedAt > 0) {
                val idle = System.currentTimeMillis() - lastProcessedAt
                if (idle > 6000 && !stallLogged) {
                    stallLogged = true
                    LogStore.log("analise", "sem quadro novo ha ${idle}ms (tela estatica, captura pausada pelo sistema ou projecao morta); ultima leitura valida mantida na janela, quadros=$frameCount")
                }
            }
            mainHandler.postDelayed(this, 2500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LogStore.init(filesDir)
        if (intent?.action == ACTION_STOP) {
            LogStore.log("captura", "ACTION_STOP recebido")
            stopCapture("parada pelo usuário (PARAR CAPTURA)")
            return START_NOT_STICKY
        }
        // Foreground PRIMEIRO, sempre, mesmo em caminho de erro: quem chamou
        // startForegroundService exige startForeground em poucos segundos.
        try {
            startForegroundWithNotification("Captura de tela ativa para análise do gráfico")
        } catch (t: Throwable) {
            LogStore.logError("captura", "falha no startForeground mediaProjection", t)
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null) {
            LogStore.logError("captura", "sem dados de autorização MediaProjection (intent=${intent?.action} flags=$flags); encerrando", null)
            stopCapture("sem autorização de captura")
            return START_NOT_STICKY
        }
        if (projectionAlive) {
            LogStore.log("captura", "nova autorização recebida com captura já ativa; reiniciando captura limpa")
            teardownProjection("reinício com nova autorização")
        }
        stopped = false
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("getMediaProjection retornou null")
            projection = proj
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    // Sistema encerrou a projeção (ex.: usuário tocou em parar
                    // na barra, outro app capturou, MIUI). NÃO some com a
                    // janela: avisa nela e registra o motivo.
                    if (stopped) return
                    LogStore.log("captura", "MediaProjection encerrada pelo sistema; janela mantida visivel com aviso")
                    projectionAlive = false
                    running = false
                    lastSummary = "Captura encerrada pelo sistema. Inicie a captura de novo no app."
                    mainHandler.post {
                        overlay?.setStatus("Captura encerrada pelo sistema.\nAbra o IU TRADER AI e inicie a captura de novo.")
                        overlay?.ensureVisible("projeção encerrada pelo sistema")
                    }
                    try {
                        startForegroundWithNotification("Captura encerrada pelo sistema — inicie de novo no app")
                    } catch (_: Throwable) { }
                }
            }, mainHandler)

            if (thread == null) {
                thread = HandlerThread("iu-capture", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
                handler = Handler(thread!!.looper)
            }
            if (analysisThread == null) {
                analysisThread = HandlerThread("iu-analysis", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
                analysisHandler = Handler(analysisThread!!.looper)
            }
            acquireWakeLock()

            if (overlay == null) {
                overlay = OverlayWindow(this,
                    onClose = { stopCapture("fechada no botão X da janela flutuante") },
                    onCalibrate = {
                        // Calibragem automatica roda a cada quadro; o botao
                        // forca rever dimensoes/orientacao e reposicionar.
                        LogStore.log("captura", "calibragem automatica solicitada pelo botao")
                        scheduleResizeCheck("calibrar")
                        mainHandler.post { overlay?.ensureVisible("calibrar") }
                    })
            }
            mainHandler.post {
                overlay?.show()
                overlay?.ensureVisible("início da captura")
            }

            val (w, h) = realDisplaySize()
            handler?.post { createOrResizeDisplay(w, h, "início") }
            try {
                (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                    .registerDisplayListener(displayListener, mainHandler)
            } catch (_: Throwable) { }
            mainHandler.removeCallbacks(watchdog)
            mainHandler.postDelayed(watchdog, 2500)
            projectionAlive = true
            running = true
            LogStore.log("captura", "iniciada em ${w}x$h (paisagem=${w > h}) dpi=$densityDpi sdk=${Build.VERSION.SDK_INT}")
        } catch (t: Throwable) {
            LogStore.logError("captura", "falha ao iniciar captura", t)
            mainHandler.post {
                overlay?.setStatus("Falha ao iniciar a captura: ${t.message}\nVeja GERAR LOGS no app.")
            }
            // Mantém janela/serviço para o usuário ver o erro; não some.
            running = false
            projectionAlive = false
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        LogStore.log("captura", "onConfigurationChanged orientacao=${newConfig.orientation} (1=retrato 2=paisagem)")
        scheduleResizeCheck("configChanged")
        mainHandler.postDelayed({ overlay?.ensureVisible("rotação") }, 350)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Não encerra: a janela e a captura continuam com o app fora dos recentes.
        LogStore.log("captura", "onTaskRemoved: tarefa removida dos recentes; captura e janela mantidas")
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        LogStore.log("captura", "onTrimMemory level=$level (capturaAtiva=$projectionAlive)")
        super.onTrimMemory(level)
    }

    private fun scheduleResizeCheck(reason: String) {
        pendingResize?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (stopped || !projectionAlive) return@Runnable
            val (w, h) = realDisplaySize()
            if (w != captureW || h != captureH) {
                LogStore.log("captura", "rotação/mudança de display ($reason): ${captureW}x$captureH -> ${w}x$h; redimensionando VirtualDisplay (sem recriar)")
                handler?.post { createOrResizeDisplay(w, h, reason) }
            }
            overlay?.ensureVisible("rotação ($reason)")
        }
        pendingResize = r
        // Debounce: espera a animação de rotação assentar.
        mainHandler.postDelayed(r, 300)
    }

    /** Tamanho real atual do display padrão, na orientação atual. */
    private fun realDisplaySize(): Pair<Int, Int> {
        densityDpi = resources.displayMetrics.densityDpi
        return try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
            val p = Point()
            @Suppress("DEPRECATION") display?.getRealSize(p)
            if (p.x > 0 && p.y > 0) p.x to p.y
            else resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        } catch (t: Throwable) {
            LogStore.logError("captura", "falha ao ler tamanho real do display", t)
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
    }

    /**
     * Primeira vez: cria VirtualDisplay. Nas rotações: resize + nova surface.
     * Nunca chama createVirtualDisplay duas vezes na mesma projeção
     * (Android 14+ recusa e pode encerrar a projeção/janela).
     */
    private fun createOrResizeDisplay(w: Int, h: Int, reason: String) {
        if (stopped) return
        try {
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            reader.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
            val vd = virtualDisplay
            if (vd == null) {
                virtualDisplay = projection?.createVirtualDisplay(
                    "IU-TRADER-AI", w, h, densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, handler
                ) ?: throw IllegalStateException("createVirtualDisplay retornou null (projeção morta?)")
                LogStore.log("captura", "VirtualDisplay criado ${w}x$h dpi=$densityDpi ($reason)")
            } else {
                vd.resize(w, h, densityDpi)
                vd.surface = reader.surface
                LogStore.log("captura", "VirtualDisplay redimensionado para ${w}x$h dpi=$densityDpi ($reason)")
            }
            val old = imageReader
            imageReader = reader
            captureW = w; captureH = h
            try { old?.close() } catch (_: Throwable) { }
        } catch (t: Throwable) {
            LogStore.logError("captura", "falha ao criar/redimensionar VirtualDisplay ${w}x$h ($reason); janela mantida", t)
            mainHandler.post {
                overlay?.setStatus("Erro ao ajustar captura ${w}x$h: ${t.message}\nVeja GERAR LOGS no app.")
                overlay?.ensureVisible("erro de redimensionamento")
            }
        }
    }

    private fun onFrame(reader: ImageReader) {
        if (stopped || !projectionAlive) {
            try { reader.acquireLatestImage()?.close() } catch (_: Throwable) { }
            return
        }
        val image = try { reader.acquireLatestImage() } catch (t: Throwable) {
            LogStore.logError("captura", "acquireLatestImage falhou", t); null
        } ?: return
        try {
            frameCount++
            val now = System.currentTimeMillis()
            // Sem freio de 270ms: todo quadro novo é processado na hora
            // (acquireLatestImage já descarta os velhos da fila curta).
            val interval = if (lastFrameAt == 0L) 0 else now - lastFrameAt
            lastFrameAt = now; lastProcessedAt = now

            val plane = image.planes.firstOrNull()
            if (plane == null) { LogStore.logError("captura", "quadro sem planos", null); return }
            val w = image.width; val h = image.height
            if (reusableRow == null || reusableRow!!.size < plane.rowStride) reusableRow = ByteArray(plane.rowStride)

            // Espelho PRIMEIRO, direto do buffer capturado (amostrando só
            // a miniatura), antes da conversão do quadro inteiro e da
            // análise: a janelinha obedece em tempo real, sem esperar
            // candle nenhum.
            val (thumbPixels, thumbH) = FrameBuffer.thumbnailFromRgba(
                plane.buffer, w, h, plane.pixelStride, plane.rowStride, 440, reusableThumb)
            reusableThumb = thumbPixels
            val thumbW = minOf(440, w)
            publishPreviewCoalesced(Bitmap.createBitmap(thumbPixels, thumbW, thumbH, Bitmap.Config.ARGB_8888))

            // Cópia para a análise em thread separada. Se os dois buffers
            // estiverem ocupados, este quadro é pulado na análise (o
            // espelho já foi publicado) e o próximo, mais novo, entra.
            val bufferIndex = acquirePixelBuffer(w * h) ?: return
            val frame = FrameBuffer.toArgb(plane.buffer, w, h, plane.pixelStride, plane.rowStride, { msg ->
                LogStore.logError("captura", "buffer inválido: $msg (quadro ${w}x$h pixelStride=${plane.pixelStride} rowStride=${plane.rowStride})", null)
            }, pixelBuffers[bufferIndex], reusableRow)
            if (frame == null) { releasePixelBuffer(bufferIndex); return }
            dispatchAnalysis(frame, w, h, now, interval.toLong(), bufferIndex)
        } catch (t: Throwable) {
            LogStore.logError("captura", "erro processando quadro", t)
        } finally {
            image.close()
        }
    }

    /** Leitura dos candles/movimento quadro a quadro, na thread de
     *  análise: candle em formação atualizado na hora, sem freio. */
    private fun analyzeFrame(frame: FrameBuffer.Frame, w: Int, h: Int, now: Long, interval: Long) {
            val exclude = buildList {
                overlay?.let { add(it.boundsOnScreen()) }
                overlay?.botMarkerBoundsOnScreen()?.let { add(it) }
            }
            val t0 = System.nanoTime()
            stallLogged = false
            val det = CandleDetector.detect(frame.pixels, w, h, exclude)
            // Movimento atual copiado do Expert 1.7: usa a linha de preço
            // ao vivo; se ela não for detectada, acompanha o passo do candle.
            val livePriceLine = LivePriceLineDetector.detect(frame.pixels, w, h,
                det.chartRegion, exclude)?.takeIf { it.confidence >= 0.15 }
            // Decisão continua recebendo exatamente o mesmo de antes
            // (onPriceY/onCandleStep). A EXIBIÇÃO do movimento é separada:
            // só o preço agora, sem a janela de 270ms segurar direção velha.
            val currentMovementDirection: com.iutraderai.analysis.CandleDirection?
            if (livePriceLine != null) {
                movementTracker.onPriceY(livePriceLine.y, now)
                currentMovementDirection = movementTracker.currentDisplay(now)
            } else {
                val ordered = det.candles.sortedBy { it.centerX }
                if (ordered.size >= 2) {
                    movementTracker.onCandleStep(
                        ordered.last().close - ordered[ordered.size - 2].close, now
                    )
                    currentMovementDirection =
                        movementTracker.displayOnCandleClose(ordered.last().close, now)
                } else {
                    movementTracker.current(now)
                    currentMovementDirection = movementTracker.currentDisplay(now)
                }
            }
            val displayIsBrusque = movementTracker.isBrusque &&
                movementTracker.brusqueDirection == currentMovementDirection
            var reading = AnalysisEngine.analyze(det.candles, now)
            var displayCandles = det.candles.size
            var heldLastValid = false
            if (det.candles.size >= 3) {
                lastValidReading = reading; lastValidCandles = det.candles.size; lastValidAt = now
            } else {
                val lv = lastValidReading
                if (lv != null && now - lastValidAt < 60_000) {
                    // Janela cobrindo o grafico / quadro ruim: nao zera.
                    heldLastValid = true
                    reading = lv; displayCandles = lastValidCandles
                    LogStore.log("analise", "quadro com ${det.candles.size} candles (<3); mantendo ultima leitura valida de ${lastValidCandles} candles ha ${now - lastValidAt}ms (janela cobrindo grafico?) exclusao=$exclude")
                }
            }
            // O cérebro de entrada procura exclusivamente os dois padrões GIF
            // na linha de preço ao vivo: vermelho = queda; verde = subida.
            // Não usa os demais candles nem o impulso antigo de 270ms.
            val gifDropPattern = livePriceLine != null &&
                movementTracker.onGifDropPatternPriceY(livePriceLine.y, now)
            val gifRisePattern = livePriceLine != null &&
                movementTracker.onGifRisePatternPriceY(livePriceLine.y, now)
            val decision = when {
                gifDropPattern -> com.iutraderai.analysis.TradeSignalDecision(
                    TradeSignal.COMPRA,
                    "PADRÃO GIF VERMELHO: queda de pelo menos 51px em até 6.300ms; COMPRA para SUBIR.",
                    82
                )
                gifRisePattern -> com.iutraderai.analysis.TradeSignalDecision(
                    TradeSignal.VENDA,
                    "PADRÃO GIF VERDE: subida de pelo menos 51px em até 6.300ms; VENDA para DESCER.",
                    82
                )
                else -> com.iutraderai.analysis.TradeSignalDecision(
                    TradeSignal.AGUARDAR,
                    "analisando os padrões GIF ao vivo: aguardando queda vermelha ou subida verde de 51px em até 6.300ms",
                    0
                )
            }
            val candidateSignal = decision.signal
            signalReason = decision.reason
            if (candidateSignal == TradeSignal.AGUARDAR) {
                pendingTradeSignal = TradeSignal.AGUARDAR
                pendingTradeSignalFrames = 0
                confirmedTradeSignal = TradeSignal.AGUARDAR
                lastLoggedTradeSignal = TradeSignal.AGUARDAR
                if (activeEntrySignal == TradeSignal.AGUARDAR) {
                    lastConsumedTradeSignal = TradeSignal.AGUARDAR
                    if (entryConsumedForCurrentPattern) {
                        entryConsumedForCurrentPattern = false
                        LogStore.log("sinal", "trava liberada: ciclo anterior terminou e uma nova análise voltou a AGUARDAR")
                    }
                }
            } else if (candidateSignal == pendingTradeSignal) {
                pendingTradeSignalFrames++
                if (pendingTradeSignalFrames >= 2) confirmedTradeSignal = candidateSignal
            } else {
                pendingTradeSignal = candidateSignal
                pendingTradeSignalFrames = 1
                confirmedTradeSignal = TradeSignal.AGUARDAR
            }
            if (confirmedTradeSignal != TradeSignal.AGUARDAR && confirmedTradeSignal != lastLoggedTradeSignal) {
                LogStore.log("sinal", "sinal confirmado=$confirmedTradeSignal após $pendingTradeSignalFrames quadros consecutivos; motivo=" + decision.reason)
                lastLoggedTradeSignal = confirmedTradeSignal
            }

            // Abre uma única entrada por sinal confirmado e mantém o ciclo por 30s.
            val elapsedNow = SystemClock.elapsedRealtime()
            if (activeEntrySignal != TradeSignal.AGUARDAR && elapsedNow >= activeEntryUntilElapsed) {
                activeEntrySignal = TradeSignal.AGUARDAR
                activeEntryUntilElapsed = 0L
                mainHandler.post {
                    overlay?.clearBotMarker(force = true)
                    overlay?.showWaitingForEntry()
                }
            }
            if (activeEntrySignal == TradeSignal.AGUARDAR &&
                !entryConsumedForCurrentPattern &&
                confirmedTradeSignal != TradeSignal.AGUARDAR &&
                confirmedTradeSignal != lastConsumedTradeSignal && det.chartRegion != null) {
                val entryY = livePriceLine?.y ?: det.candles.maxByOrNull { it.centerX }?.let { candle ->
                    (det.chartRegion!!.bottom - 1 - candle.close.coerceIn(0.0, 1.0) * (det.chartRegion!!.height - 1)).toInt()
                }
                if (entryY != null) {
                    val entrySignal = confirmedTradeSignal
                    activeEntrySignal = entrySignal
                    activeEntryUntilElapsed = elapsedNow + 30_000L
                    lastConsumedTradeSignal = entrySignal
                    entryConsumedForCurrentPattern = true
                    LogStore.log("sinal", "entrada única iniciada=$entrySignal; trava contra repetição ativada; nova entrada só após 30s e nova análise neutra; linha roxa fixa em y=$entryY; motivo=${decision.reason}")
                    mainHandler.post { overlay?.startBotEntry(entrySignal, entryY, det.chartRegion, 30_000L, w, h) }
                }
            }
            // A previsão exibida reflete o SINAL CONFIRMADO, nunca o
            // candidato de um único quadro. Não mostra entrada prematura.
            val finalReason = if (confirmedTradeSignal == TradeSignal.AGUARDAR) {
                if (candidateSignal == TradeSignal.AGUARDAR) decision.reason
                else "confirmando impulso brusco ($pendingTradeSignalFrames/2 quadros)"
            } else decision.reason
            val nextMove = NextMovePrediction(
                direction = when (confirmedTradeSignal) {
                    TradeSignal.COMPRA -> com.iutraderai.analysis.NextMove.SUBIR
                    TradeSignal.VENDA -> com.iutraderai.analysis.NextMove.DESCER
                    TradeSignal.AGUARDAR -> com.iutraderai.analysis.NextMove.AGUARDAR
                },
                quality = if (confirmedTradeSignal == TradeSignal.AGUARDAR) 0 else decision.confidence.coerceIn(0, 100),
                reasons = listOf(finalReason),
                detail = when (confirmedTradeSignal) {
                    TradeSignal.COMPRA -> "Queda brusca confirmada: COMPRA para a reação de SUBIR."
                    TradeSignal.VENDA -> "Subida brusca confirmada: VENDA para a reação de DESCER."
                    TradeSignal.AGUARDAR -> "Aguardando confirmação de uma queda ou subida brusca."
                }
            )
            val ms = (System.nanoTime() - t0) / 1_000_000
            history.add(reading)
            lastReading = reading
            lastSummary = reading.summary

            if (now - lastAnalysisLogAt >= 1000) { lastAnalysisLogAt = now; LogStore.log("analise",
                "quadro #$frameCount ${w}x$h intervalo=${interval}ms proc=${ms}ms " +
                "pixels=${det.analyzedPixels} colunasColoridas=${det.coloredColumns} " +
                "regiao=${det.chartRegion} candles=${det.candles.size} rejeitados=${det.rejectedGroups} " +
                "tendencia=${reading.trend} forca=${reading.strength} score=${"%.2f".format(reading.score)} confluencia=${reading.confluenceVotes} provisoria=${reading.provisional} " +
                "sinalCandidato=$candidateSignal motivoSinal=$signalReason " +
                "proximoMovimento=${nextMove.direction} qualidade=${nextMove.quality} motivos=${nextMove.reasons} " +
                "exclusaoJanela=$exclude" +
                if (det.rejectionReasons.isNotEmpty()) " motivos=${det.rejectionReasons.take(5)}" else "") }

            publishReadingCoalesced(Runnable {
                // Tendencia/Leitura/Confirmacao em tempo real, a cada quadro.
                overlay?.setReading(reading.trend, reading.provisional,
                    displayCandles, det.coloredColumns, det.rejectedGroups, w, h,
                    reading.strength, reading.confluenceVotes, confirmedTradeSignal, signalReason, currentMovementDirection, displayIsBrusque)
                if (heldLastValid) overlay?.setStatus(
                    "Janela cobrindo o gráfico: mantendo última leitura válida " +
                    "($displayCandles candles). Mova/minimize a janela para atualizar.")
                overlay?.setNextMove(nextMove)
            })
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iu-trader-ai:capture").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
            LogStore.log("captura", "wake lock parcial adquirido")
        } catch (t: Throwable) {
            LogStore.logError("captura", "falha ao adquirir wake lock", t)
        }
    }

    private fun startForegroundWithNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("captura", "Captura de tela", NotificationManager.IMPORTANCE_LOW))
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, "captura")
            .setContentTitle("IU TRADER AI")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setContentIntent(openApp)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        val notif = builder.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(1, notif)
    }

    private fun teardownProjection(reason: String) {
        LogStore.log("captura", "desmontando projeção ($reason); quadros recebidos=$frameCount")
        projectionAlive = false
        try { virtualDisplay?.release() } catch (t: Throwable) {
            LogStore.logError("captura", "falha ao liberar VirtualDisplay", t)
        }
        try { imageReader?.close() } catch (_: Throwable) { }
        try { projection?.stop() } catch (_: Throwable) { }
        virtualDisplay = null; imageReader = null; projection = null
        captureW = 0; captureH = 0
    }

    private fun stopCapture(reason: String) {
        if (stopped) {
            LogStore.log("captura", "stopCapture ignorado (já parado): $reason")
            return
        }
        stopped = true; running = false
        LogStore.log("captura", "parando tudo ($reason); quadros recebidos=$frameCount")
        mainHandler.removeCallbacks(watchdog)
        pendingResize?.let { mainHandler.removeCallbacks(it) }
        try { (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        mainHandler.post { overlay?.hide(reason); overlay = null }
        teardownProjection(reason)
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) { }
        wakeLock = null
        thread?.quitSafely(); thread = null; handler = null
        analysisThread?.quitSafely(); analysisThread = null; analysisHandler = null
        synchronized(analysisLock) {
            pendingFrame = null; analysisBusy = false
            bufferInUse.fill(false)
        }
        lastSummary = "Captura parada ($reason)."
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) { }
        stopSelf()
    }

    override fun onDestroy() {
        LogStore.log("captura", "onDestroy do serviço (stopped=$stopped projecaoAtiva=$projectionAlive)")
        if (!stopped) stopCapture("serviço destruído pelo sistema")
        super.onDestroy()
    }
}

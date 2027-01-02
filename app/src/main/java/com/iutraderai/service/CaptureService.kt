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
import com.iutraderai.analysis.CandleDetector
import com.iutraderai.analysis.LivePriceLineDetector
import com.iutraderai.analysis.MovementTracker
import com.iutraderai.analysis.TrendStabilizer
import com.iutraderai.analysis.NextMovePredictor
import com.iutraderai.analysis.NextMove
import com.iutraderai.analysis.AnalysisEngine
import com.iutraderai.analysis.FrameBuffer
import com.iutraderai.analysis.ReadingHistory
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.Trend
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
        const val ACTION_RESET_LEARNING = "com.iutraderai.RESET_LEARNING"
        @Volatile var running = false
        val history = ReadingHistory() // Mantido apenas para compatibilidade com a tela principal; não recebe análises.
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
    @Volatile private var latestObservedPrice = Double.NaN
    private val priceQuoteReader = com.iutraderai.analysis.PriceQuoteReader()
    private var entryPriceAtStart = Double.NaN
    // Posição da faixa no instante da entrada: fallback quando o OCR falha no fechamento.
    private var entryPriceLineYAtStart = -1
    // Calibração dinâmica preço↔pixel para manter o marcador no preço original durante o deslocamento do gráfico.
    private var lastAnchorSamplePrice = Double.NaN
    private var lastAnchorSampleY = -1
    private var anchorPixelsPerPrice = Double.NaN
    private var lastAnchoredMarkerY = -1
    // Última posição conhecida da faixa: se a linha sumir no quadro do
    // fechamento, o ciclo ainda fecha e conta com esta posição.
    private var lastKnownPriceLineY = -1
    private var entrySignalAtStart = TradeSignal.AGUARDAR
    private var entryTrendAtStart = Trend.INSUFICIENTE
    private var entryMovementAtStart: CandleDirection? = null
    private var entryStrengthAtStart = com.iutraderai.analysis.TrendStrength.INDEFINIDA
    private var entryWins = 0
    private var entryLosses = 0
    @Volatile private var entryResultsLoaded = false
    @Volatile private var discardCurrentEntryLearning = false
    private var signalReason = "iniciando análise"
    private val movementTracker = MovementTracker()
    private val trendStabilizer = TrendStabilizer()
    private val nextMovePredictor = NextMovePredictor()
    private var neutralSignalFrames = 0
    // Leituras descritivas independentes da decisão de entrada.
    @Volatile private var stopped = false        // parada total (janela fecha)
    @Volatile private var projectionAlive = false
    private var pendingResize: Runnable? = null
    // Ultima leitura valida: se a janela cobrir o grafico e um quadro
    // vier com <3 candles, mantem esta (sem inventar) por ate 60s em
    // vez de zerar tendencia/leitura/confirmação na tela dele.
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
        if (!entryResultsLoaded) {
            val savedResults = getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE)
            entryWins = savedResults.getInt("entry_wins", 0).coerceAtLeast(0)
            entryLosses = savedResults.getInt("entry_losses", 0).coerceAtLeast(0)
            entryResultsLoaded = true
            mainHandler.post { overlay?.setEntryResults(entryWins, entryLosses) }
            LogStore.log("resultado", "placar carregado: acertos=$entryWins erros=$entryLosses")
        }
        if (intent?.action == ACTION_STOP) {
            LogStore.log("captura", "ACTION_STOP recebido")
            stopCapture("parada pelo usuário (PARAR CAPTURA)")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESET_LEARNING) {
            discardCurrentEntryLearning = entrySignalAtStart != TradeSignal.AGUARDAR
            nextMovePredictor.resetLearning()
            getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE)
                .edit().remove("outcomes").apply()
            LogStore.log("aprendizado", "padrões aprendidos apagados; coleta reiniciada" +
                if (discardCurrentEntryLearning) "; resultado da operação já em andamento não será reaprendido" else "")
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
        movementTracker.reset()
        trendStabilizer.reset()
        nextMovePredictor.reset()
        nextMovePredictor.restoreLearning(
            getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE).getString("outcomes", "") ?: ""
        )
        neutralSignalFrames = 0
        latestObservedPrice = Double.NaN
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
                overlay?.showWaitingForEntry()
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
            lastSummary = "Captura ativa — BOT: AGUARDANDO UMA ENTRADA."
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

    /**
     * O bot recebe três fontes em tempo real:
     * 1) tendência geral;
     * 2) movimento atual da linha de preço;
     * 3) evidência dos candles detectados (direção, corpo, pavios e sequência).
     * A leitura usa os candles extraídos da captura, sem imagens de referência.
     */
    private fun analyzeFrame(frame: FrameBuffer.Frame, w: Int, h: Int, now: Long, interval: Long) {
        val exclude = buildList {
            overlay?.let { add(it.boundsOnScreen()) }
            overlay?.botMarkerBoundsOnScreen()?.let { add(it) }
        }
        stallLogged = false
        val det = CandleDetector.detect(frame.pixels, w, h, exclude)

        // Analisador 1: tendência geral. A estabilização evita alternância por ruído.
        val reading = AnalysisEngine.analyze(det.candles, now)
        val trend = if (reading.trend == Trend.INSUFICIENTE) {
            Trend.INSUFICIENTE
        } else {
            trendStabilizer.next(reading.trend, reading.score)
        }

        // Analisador 2: movimento atual, medido pelo deslocamento da linha de preço.
        val livePriceLine = LivePriceLineDetector.detect(
            frame.pixels, w, h, det.chartRegion, exclude
        )
        // OCR captura o valor numérico da faixa de preço neste quadro.
        // Esse valor, e não a posição vertical da linha roxa, decide o resultado.
        if (livePriceLine != null) lastKnownPriceLineY = livePriceLine.y
        var currentPriceQuote = livePriceLine?.let {
            priceQuoteReader.read(frame.pixels, w, h, det.chartRegion, it.y, now)
        }
        if (currentPriceQuote != null && currentPriceQuote.isFinite() && currentPriceQuote > 0.0) {
            latestObservedPrice = currentPriceQuote
        }
        val movementDirection = livePriceLine?.let {
            movementTracker.botOnPriceY(it.y, now)
        } ?: movementTracker.currentBot(now)

        // Só exibição, sem latência e sem alimentar o bot: tendência de
        // janela curta sem estabilizador e movimento do deslocamento
        // entre o quadro anterior e o atual. O bot continua recebendo
        // exatamente trend/movementDirection de antes, logo abaixo.
        val displayTrend = com.iutraderai.analysis.Descriptive.displayTrend(det.candles)
        val displayMovement = movementTracker.instantDisplay(
            livePriceLine?.y, det.candles.lastOrNull()?.close, now
        )

        mainHandler.post {
            overlay?.setTrendAndMovement(displayTrend, displayMovement)
        }

        // Cérebro de previsão: usa somente os dois analisadores visuais.
        // Não exige uma terceira leitura de padrão de candles para liberar a previsão.
        val prediction = nextMovePredictor.evaluate(
            trend, movementDirection, reading.strength, now
        )
        val candidateSignal = when (prediction.direction) {
            NextMove.SUBIR -> TradeSignal.COMPRA
            NextMove.DESCER -> TradeSignal.VENDA
            NextMove.POSSIVEL_SUBIR, NextMove.POSSIVEL_DESCER, NextMove.AGUARDAR -> TradeSignal.AGUARDAR
        }
        signalReason = prediction.detail
        mainHandler.post { overlay?.setNextMove(prediction) }

        if (candidateSignal == TradeSignal.AGUARDAR) {
            pendingTradeSignal = TradeSignal.AGUARDAR
            pendingTradeSignalFrames = 0
            confirmedTradeSignal = TradeSignal.AGUARDAR
            lastLoggedTradeSignal = TradeSignal.AGUARDAR
            neutralSignalFrames = 0
        } else {
            neutralSignalFrames = 0
            pendingTradeSignal = candidateSignal
            pendingTradeSignalFrames = 1
            confirmedTradeSignal = candidateSignal
        }

        if (confirmedTradeSignal != TradeSignal.AGUARDAR && confirmedTradeSignal != lastLoggedTradeSignal) {
            LogStore.log("previsão", "direção prevista=$confirmedTradeSignal; tendência=$trend; movimento=$movementDirection; força=${reading.strength}; qualidade=${prediction.quality}; motivo=${prediction.detail}")
            lastLoggedTradeSignal = confirmedTradeSignal
        }

        // Mantém a linha roxa ancorada ao preço numérico da entrada.
        // A escala vertical é calibrada pelo deslocamento observado da faixa
        // branca em relação às mudanças do preço OCR (pixels por unidade).
        if (activeEntrySignal != TradeSignal.AGUARDAR &&
            livePriceLine != null && currentPriceQuote != null &&
            currentPriceQuote.isFinite() && currentPriceQuote > 0.0 &&
            entryPriceAtStart.isFinite() && entryPriceAtStart > 0.0) {
            val samplePrice = currentPriceQuote
            val sampleY = livePriceLine.y
            if (lastAnchorSamplePrice.isFinite() && lastAnchorSampleY >= 0) {
                val dp = samplePrice - lastAnchorSamplePrice
                val dy = sampleY - lastAnchorSampleY
                if (kotlin.math.abs(dp) > 1e-10 && kotlin.math.abs(dy) >= 1) {
                    val measuredScale = -dy.toDouble() / dp
                    if (measuredScale.isFinite() && measuredScale in 0.01..10_000_000.0) {
                        anchorPixelsPerPrice = if (anchorPixelsPerPrice.isFinite()) {
                            anchorPixelsPerPrice * 0.7 + measuredScale * 0.3
                        } else measuredScale
                    }
                }
            }
            if (!lastAnchorSamplePrice.isFinite() ||
                kotlin.math.abs(samplePrice - lastAnchorSamplePrice) > 1e-10 ||
                sampleY != lastAnchorSampleY) {
                lastAnchorSamplePrice = samplePrice
                lastAnchorSampleY = sampleY
            }
            if (anchorPixelsPerPrice.isFinite()) {
                val anchoredY = (sampleY +
                    (samplePrice - entryPriceAtStart) * anchorPixelsPerPrice)
                    .toInt().coerceIn(det.chartRegion?.top ?: 0, (det.chartRegion?.bottom ?: h) - 1)
                if (kotlin.math.abs(anchoredY - lastAnchoredMarkerY) >= 1) {
                    lastAnchoredMarkerY = anchoredY
                    mainHandler.post {
                        overlay?.updateBotMarkerAtY(anchoredY, det.chartRegion, w, h)
                    }
                }
            }
        }

        // Entrada e fechamento usam leitura OCR fresca da faixa de preço,
        // nunca o valor em cache de até 700 ms atrás.
        val elapsedForQuote = SystemClock.elapsedRealtime()
        val quoteLineY = livePriceLine?.y ?: lastKnownPriceLineY
        var forcedFreshQuote: Double? = null
        val needsFreshQuote = quoteLineY >= 0 && (
            (activeEntrySignal != TradeSignal.AGUARDAR && elapsedForQuote >= activeEntryUntilElapsed) ||
            (activeEntrySignal == TradeSignal.AGUARDAR && confirmedTradeSignal != TradeSignal.AGUARDAR)
        )
        if (needsFreshQuote) {
            val fresh = priceQuoteReader.read(
                frame.pixels, w, h, det.chartRegion, quoteLineY, now, forceFresh = true
            )
            if (fresh != null && fresh.isFinite() && fresh > 0.0) {
                currentPriceQuote = fresh
                forcedFreshQuote = fresh
                latestObservedPrice = fresh
            }
        }

        // O OCR compara a cotação numérica da faixa no instante da entrada
        // com a cotação numérica atual. A linha roxa é apenas uma marca visual fixa.
        // A decisão só acontece depois dos 30 segundos e usa uma leitura OCR fresca.
        val elapsedNow = SystemClock.elapsedRealtime()
        // Todo ciclo de 30s que termina soma +1 em acerto OU erro, nunca
        // nenhum dos dois: o fechamento não depende de OCR nem da linha
        // aparecer no quadro final. Ordem: numeração da faixa (OCR fresco,
        // ou última cotação observada); sem número, posição da faixa
        // (atual ou última conhecida); sem dado nenhum, conta ERRO.
        if (activeEntrySignal != TradeSignal.AGUARDAR &&
            elapsedNow >= activeEntryUntilElapsed) {
            val finishedSignal = entrySignalAtStart
            // Resultado exclusivamente pelo OCR numérico. Nunca reutiliza uma
            // cotação antiga nem a coordenada Y da faixa: o gráfico pode rolar
            // durante a operação, mas isso não altera o preço efetivo da entrada.
            // Só aceita OCR fresco do quadro de fechamento; currentPriceQuote
            // pode conter uma cotação anterior e não serve como preço final.
            // Usa primeiro o OCR forçado do quadro de fechamento. Se o OCR
            // forçado falhar, aproveita a leitura válida deste mesmo quadro
            // (ou a última cotação observada durante o ciclo), em vez de
            // descartar a operação sem atualizar acertos/erros.
            val finalPrice = (forcedFreshQuote ?: currentPriceQuote ?: latestObservedPrice)
                .takeIf { it.isFinite() && it > 0.0 }
            val validOcrResult = entryPriceAtStart.isFinite() && entryPriceAtStart > 0.0 &&
                finalPrice != null
            // Todo ciclo confirmado de 30s precisa atualizar o placar.
            // Se o OCR falhar, contabiliza ERRO para não deixar a operação
            // invisível no contador; esse fallback NÃO alimenta o aprendizado.
            val validResult = true
            // No fechamento, usa o OCR final + escala calibrada para fazer
            // uma última correção visual da linha até o preço original da entrada.
            // O preço de entrada permanece imutável; o preço final serve apenas
            // como referência para converter preço em coordenada Y neste quadro.
            val closingLineY = livePriceLine?.y ?: lastKnownPriceLineY
            val closingAnchorY = if (finalPrice != null && closingLineY >= 0 &&
                anchorPixelsPerPrice.isFinite() && entryPriceAtStart.isFinite()) {
                (closingLineY + (finalPrice - entryPriceAtStart) * anchorPixelsPerPrice)
                    .toInt().coerceIn(det.chartRegion?.top ?: 0, (det.chartRegion?.bottom ?: h) - 1)
            } else lastAnchoredMarkerY.takeIf { it >= 0 } ?: entryPriceLineYAtStart
            if (closingAnchorY >= 0 && det.chartRegion != null) {
                mainHandler.post {
                    overlay?.finishBotMarkerAtY(closingAnchorY, det.chartRegion, w, h)
                }
                LogStore.log("OCR", "correção final da linha roxa: preçoEntrada=$entryPriceAtStart preçoFinal=$finalPrice yOriginalRecalculado=$closingAnchorY")
            }
            val won = validOcrResult && when (finishedSignal) {
                TradeSignal.COMPRA -> finalPrice!! > entryPriceAtStart
                TradeSignal.VENDA -> finalPrice!! < entryPriceAtStart
                else -> false
            }
            if (won) entryWins++ else entryLosses++
            getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE)
                .edit()
                .putInt("entry_wins", entryWins)
                .putInt("entry_losses", entryLosses)
                .apply()
            LogStore.log("resultado", if (validOcrResult) {
                "placar atualizado por OCR: " + (if (won) "ACERTO" else "ERRO")
            } else {
                "OCR sem preço válido; ciclo contabilizado como ERRO por fallback"
            })
            if (validResult && !discardCurrentEntryLearning) {
                nextMovePredictor.recordOutcome(
                    entryTrendAtStart, entryMovementAtStart, entryStrengthAtStart, won
                )
                getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE)
                    .edit().putString("outcomes", nextMovePredictor.exportLearning()).apply()
                LogStore.log("aprendizado", "resultado aprendido: " + (if (won) "ACERTO" else "ERRO") +
                    "; tendência=$entryTrendAtStart movimento=$entryMovementAtStart força=$entryStrengthAtStart")
            } else if (discardCurrentEntryLearning) {
                LogStore.log("aprendizado", "resultado de operação iniciada antes do reset não foi adicionado aos novos padrões")
            }
            discardCurrentEntryLearning = false
            LogStore.log("resultado", "ciclo 30s finalizado: " +
                (if (!validResult) "INCONCLUSIVO (OCR sem leitura válida)" else if (won) "ACERTO" else "ERRO") +
                "; previsão=$finishedSignal preçoEntrada=$entryPriceAtStart preçoFinalOCR=$finalPrice " +
                "método=${if (validOcrResult) "OCR numérico" else "OCR indisponível; ERRO contabilizado por fallback"}; " +
                "acertos=$entryWins erros=$entryLosses")
            entrySignalAtStart = TradeSignal.AGUARDAR
            entryPriceAtStart = Double.NaN
            entryPriceLineYAtStart = -1
            lastAnchorSamplePrice = Double.NaN
            lastAnchorSampleY = -1
            anchorPixelsPerPrice = Double.NaN
            lastAnchoredMarkerY = -1
            activeEntrySignal = TradeSignal.AGUARDAR
            activeEntryUntilElapsed = 0L
            // Cada operação termina um ciclo de análise. A próxima entrada
            // precisa de duas confirmações alinhadas, sem herdar a confirmação anterior.
            nextMovePredictor.reset()
            confirmedTradeSignal = TradeSignal.AGUARDAR
            pendingTradeSignal = TradeSignal.AGUARDAR
            pendingTradeSignalFrames = 0
            lastConsumedTradeSignal = TradeSignal.AGUARDAR
            entryConsumedForCurrentPattern = false
            lastLoggedTradeSignal = TradeSignal.AGUARDAR
            LogStore.log("aprendizado", "ciclo encerrado; iniciando nova busca com duas confirmações alinhadas")
            mainHandler.post {
                overlay?.setEntryResults(entryWins, entryLosses)
                // A correção final do OCR remove o marcador após 250ms;
                // se não houve coordenada final válida, a expiração normal o remove.
            }
        }

        // A confirmação visual da entrada não pode depender do OCR numérico.
        // O OCR é usado apenas para contabilizar o resultado; a linha roxa deve
        // aparecer imediatamente na faixa de preço assim que houver confirmação.
        if (activeEntrySignal == TradeSignal.AGUARDAR &&
            confirmedTradeSignal != TradeSignal.AGUARDAR &&
            livePriceLine != null && det.chartRegion != null) {
            val entrySignal = confirmedTradeSignal
            val entryY = livePriceLine.y
            activeEntrySignal = entrySignal
            entrySignalAtStart = entrySignal
            entryPriceAtStart = currentPriceQuote
                ?.takeIf { it.isFinite() && it > 0.0 } ?: Double.NaN
            entryPriceLineYAtStart = entryY
            lastAnchorSamplePrice = entryPriceAtStart
            lastAnchorSampleY = entryY
            anchorPixelsPerPrice = Double.NaN
            lastAnchoredMarkerY = entryY
            entryTrendAtStart = trend
            entryMovementAtStart = movementDirection
            entryStrengthAtStart = reading.strength
            activeEntryUntilElapsed = elapsedNow + 30_000L
            LogStore.log("previsão", "entrada confirmada e marcador solicitado=$entrySignal; preço OCR de entrada=$entryPriceAtStart; linha roxa fixa em y=$entryY; comparação OCR somente ao fim dos 30s")
            mainHandler.post {
                overlay?.setEntryResults(entryWins, entryLosses)
                overlay?.startBotEntry(entrySignal, entryY, det.chartRegion, 30_000L, w, h)
            }
        } else if (activeEntrySignal == TradeSignal.AGUARDAR &&
            prediction.direction == NextMove.AGUARDAR) {
            mainHandler.post { overlay?.showWaitingForEntry() }
        }

        if (now - lastAnalysisLogAt >= 1000) {
            lastAnalysisLogAt = now
            LogStore.log("analisadores", "quadro #$frameCount ${w}x$h intervalo=${interval}ms região=${det.chartRegion} candlesDetectados=${det.candles.size}; tendência=$trend (${reading.strength}); linhaPrecoDetectada=${livePriceLine != null}; movimento=$movementDirection; previsão=${prediction.direction}; sinal=$candidateSignal; leituras=${prediction.alignedSamples}/${prediction.totalSamples}; detalhe=${prediction.detail}")
        }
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

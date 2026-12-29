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
import android.provider.Settings
import android.view.Display
import com.iutraderai.analysis.AnalysisEngine
import com.iutraderai.analysis.LivePriceLineDetector
import com.iutraderai.analysis.CandleDedup
import com.iutraderai.analysis.ClosedCandles
import com.iutraderai.analysis.CandleSequenceTracker
import com.iutraderai.analysis.ConsistencyTracker
import com.iutraderai.analysis.StrengthSmoother
import com.iutraderai.analysis.CandleDetector
import com.iutraderai.analysis.MarkerRegionGate
import com.iutraderai.analysis.DetailedTrendDisplay
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.FrameBuffer
import com.iutraderai.analysis.Reading
import com.iutraderai.analysis.NextMove
import com.iutraderai.analysis.NextMovePrediction
import com.iutraderai.analysis.NextMovePredictor
import com.iutraderai.analysis.ReadingHistory
import com.iutraderai.analysis.ReadingStability
import com.iutraderai.analysis.SceneChangeDetector
import com.iutraderai.analysis.SceneSignatures
import com.iutraderai.analysis.SmarterAnalyzer
import com.iutraderai.analysis.TrendStabilizer
import com.iutraderai.analysis.Trend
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
    @Volatile private var stopped = false        // parada total (janela fecha)
    @Volatile private var projectionAlive = false
    private var pendingResize: Runnable? = null
    // Ultima leitura valida: se a janela cobrir o grafico e um quadro
    // vier com <3 candles, mantem esta (sem inventar) por ate 60s em
    // vez de zerar tendencia/leitura/confirmação na tela dele.
    @Volatile private var lastValidReading: Reading? = null
    private val stabilizer = TrendStabilizer(confirmFrames = 2)
    private val readingStability = ReadingStability()
    @Volatile private var lastValidCandles = 0
    @Volatile private var lastValidAt = 0L
    @Volatile private var stallLogged = false
    // Calibragem pendente (manual pelo botao ou automatica por mudanca
    // de grafico/timeframe): forca o proximo quadro a recalibrar.
    @Volatile private var pendingCalibration: String? = null
    @Volatile private var pendingCalibrationAuto = false
    private val sceneDetector = SceneChangeDetector()
    private val smarter = SmarterAnalyzer()
    // 1.7: consistência das leituras, fechamento de candle e força suave.
    private val consistency = ConsistencyTracker()
    private val sequenceTracker = CandleSequenceTracker()
    private val strengthSmoother = StrengthSmoother(alpha = 0.65)
    private val signalCycle = com.iutraderai.analysis.SignalCycleController()
    // Marcador visual: congela o Y exato da linha do Equador no instante da entrada.
    // Não tenta reencontrar candles em quadros seguintes, evitando saltos para outro candle/canvas.
    private var activeMarkerEntryY: Int? = null
    // GRUDADA NO CANDLE (1.25): âncoras dos candles fechados na compra
    // + fração do Y dentro da região (fallback). A cada quadro o Y da
    // linha é recalculado do gráfico atual: acompanha zoom/posição/
    // escala sem descolar do candle, sem seguir o preço ao vivo.
    private var markerRegionFraction: Double? = null
    private var markerCurrentY: Double? = null
    // 1.27: linha FIXA no Y da compra. Sem âncoras em candles (elas
    // arrastavam a linha atrás do gráfico subindo). Só reposiciona
    // com mudança grande e sustentada da região/escala (zoom/rolagem
    // manual), via MarkerRegionGate. Segmento recortado (1.26) fica.
    private var markerGate: MarkerRegionGate? = null
    private var markerLineRegion: com.iutraderai.analysis.RectPx? = null
    // Mesmo relógio da trava na OverlayWindow (elapsedRealtime).
    private var activeMarkerUntilElapsed = 0L
    private var reusablePixels: IntArray? = null
    private var reusableThumb: IntArray? = null
    @Volatile private var botCorrectCount = 0
    @Volatile private var botWrongCount = 0
    // Movimento atual independente do BOT: acompanha somente a linha de preço ao vivo.
    private var movementReferencePrice: Double? = null
    private var currentMovementDirection: CandleDirection? = null
    private var movementLastChangedAt = 0L

    // 1.27: placar só muda depois que os 30s terminam. Resultado que
    // chega durante a contagem fica na fila e só entra no placar
    // quando o marcador expira (antes aparecia "acertou" no meio).
    private val pendingScoreEvents =
        mutableListOf<com.iutraderai.analysis.SignalCycleController.EventType>()

    private fun recordBotAccuracy(type: com.iutraderai.analysis.SignalCycleController.EventType) {
        val counting = activeMarkerUntilElapsed != 0L &&
            SystemClock.elapsedRealtime() < activeMarkerUntilElapsed
        if (counting) {
            pendingScoreEvents.add(type)
            return
        }
        flushPendingScore()
        applyBotAccuracy(type)
    }

    private fun flushPendingScore() {
        if (pendingScoreEvents.isEmpty()) return
        val queued = pendingScoreEvents.toList()
        pendingScoreEvents.clear()
        queued.forEach { applyBotAccuracy(it) }
    }

    private fun applyBotAccuracy(type: com.iutraderai.analysis.SignalCycleController.EventType) {
        when (type) {
            com.iutraderai.analysis.SignalCycleController.EventType.BOT_APPROVED -> botCorrectCount++
            com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_MISSED,
            com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_TIMED_OUT -> botWrongCount++
            else -> return
        }
        LogStore.log("precisao-bot", "acertos=$botCorrectCount erros=$botWrongCount resultado=$type")
        mainHandler.post { overlay?.setBotAccuracy(botCorrectCount, botWrongCount) }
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
                thread = HandlerThread("iu-capture").apply { start() }
                handler = Handler(thread!!.looper)
            }
            acquireWakeLock()

            if (overlay == null) {
                overlay = OverlayWindow(this,
                    onClose = { stopCapture("fechada no botão X da janela flutuante") },
                    onCalibrate = { requestCalibration("manual (botao)", auto = false) })
            }
            mainHandler.post {
                overlay?.show()
                overlay?.setBotAccuracy(botCorrectCount, botWrongCount)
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

    /**
     * Pede recalibragem de verdade: limpa leitura anterior/estabilidade,
     * forca o proximo quadro (sem esperar o intervalo normal) a detectar
     * a regiao do grafico do zero e mostra feedback na janela. Motivo
     * (manual ou mudanca detectada) vai para o log.
     */
    private fun requestCalibration(reason: String, auto: Boolean) {
        LogStore.log("calibragem", "solicitada: motivo=$reason automatica=$auto")
        pendingCalibration = reason
        pendingCalibrationAuto = auto
        lastValidReading = null; lastValidCandles = 0; lastValidAt = 0
        stabilizer.reset(); readingStability.reset(); smarter.reset()
        consistency.reset(); sequenceTracker.reset(); strengthSmoother.reset()
        lastProcessedAt = 0 // proximo quadro processa ja, sem throttle
        scheduleResizeCheck("calibrar")
        mainHandler.post {
            overlay?.showCalibrating(auto)
            overlay?.ensureVisible("calibrar")
        }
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
            // Tempo real (pedido dele, sem economia que atrase): quadro
            // analisado a cada ~200ms (antes 450ms). O processamento roda
            // na thread de captura e o acquireLatestImage descarta quadro
            // velho, entao nao acumula atraso nem trava a janela; se um
            // quadro demorar mais que isso, o seguinte entra logo depois.
            // Sem limite artificial de FPS: processa cada quadro mais recente assim que chega.
            val interval = if (lastFrameAt == 0L) 0 else now - lastFrameAt
            lastFrameAt = now; lastProcessedAt = now

            val plane = image.planes.firstOrNull()
            if (plane == null) { LogStore.logError("captura", "quadro sem planos", null); return }
            val w = image.width; val h = image.height
            val frame = FrameBuffer.toArgb(plane.buffer, w, h, plane.pixelStride, plane.rowStride,
                reuse = reusablePixels) { msg ->
                    LogStore.logError("captura", "buffer inválido: $msg (quadro ${w}x$h pixelStride=${plane.pixelStride} rowStride=${plane.rowStride})", null)
                } ?: return
            reusablePixels = frame.pixels

            val exclude = overlay?.let { ov -> listOfNotNull(ov.boundsOnScreen(), ov.botMarkerBoundsOnScreen()) } ?: emptyList()
            val t0 = System.nanoTime()
            stallLogged = false
            val det = CandleDetector.detect(frame.pixels, w, h, exclude)
            val livePriceLine = LivePriceLineDetector.detect(frame.pixels, w, h, det.chartRegion, exclude)
            // Movimento atual calculado já no começo do quadro, direto da
            // linha de preço, sem esperar cena/análise/refinos (1.20).
            livePriceLine?.takeIf { it.confidence >= 0.15 }?.let { line ->
                val reference = movementReferencePrice
                if (reference == null) {
                    movementReferencePrice = line.normalizedPrice
                } else {
                    val delta = line.normalizedPrice - reference
                    if (kotlin.math.abs(delta) >= 0.0015) {
                        currentMovementDirection = if (delta > 0.0)
                            CandleDirection.ALTA else CandleDirection.BAIXA
                        movementReferencePrice = line.normalizedPrice
                        movementLastChangedAt = now
                    }
                }
            }
            if (movementLastChangedAt > 0L && now - movementLastChangedAt >= 1_800L) {
                currentMovementDirection = CandleDirection.NEUTRO
                livePriceLine?.let { movementReferencePrice = it.normalizedPrice }
                movementLastChangedAt = 0L
            }
            // Calibragem: manual pendente ou mudanca brusca de cena
            // (troca de grafico/timeframe) detectada entre quadros.
            val signature = SceneSignatures.from(frame.pixels, w, h, exclude, det)
            var calibrationDone: Pair<String, Boolean>? = null
            val pending = pendingCalibration
            if (pending != null) {
                pendingCalibration = null
                sceneDetector.markCalibrated(signature, now)
                calibrationDone = pending to pendingCalibrationAuto
                LogStore.log("calibragem", "concluida: motivo=$pending automatica=$pendingCalibrationAuto regiao=${det.chartRegion} candles=${det.candles.size} colunasColoridas=${det.coloredColumns}")
            } else {
                val change = sceneDetector.observe(signature, now)
                if (change != null) {
                    LogStore.log("calibragem", "mudanca brusca de grafico/timeframe detectada: $change; recalibrando sozinho")
                    lastValidReading = null; lastValidCandles = 0; lastValidAt = 0
                    stabilizer.reset(); readingStability.reset(); smarter.reset()
        consistency.reset(); sequenceTracker.reset(); strengthSmoother.reset()
                    calibrationDone = "mudanca detectada ($change)" to true
                    LogStore.log("calibragem", "concluida: motivo=mudanca detectada automatica=true regiao=${det.chartRegion} candles=${det.candles.size}")
                    mainHandler.post { overlay?.showCalibrating(auto = true) }
                }
            }
            // Lista deduplicada uma vez por quadro, reaproveitada abaixo.
            val (dedupedCandles, _) = CandleDedup.dedupe(det.candles)
            var reading = AnalysisEngine.analyze(det.candles, now, smarter)
            if (det.candles.size >= 3) {
                val stable = stabilizer.next(reading.trend, reading.score,
                    reading.regime, reading.confidence)
                // Confiança exibida combina qualidade/concordância do
                // quadro com a estabilidade da leitura entre quadros.
                val stability = readingStability.record(stable, reading.score)
                val adjusted = (reading.confidence * (0.65 + 0.35 * stability))
                    .coerceIn(0.0, 0.96)
                reading = reading.copy(trend = stable, confidence = adjusted,
                    strength = strengthSmoother.next(reading.score, stable))
                // Consistência: registra por candle FECHADO novo e confere
                // a direção nos candles seguintes (registro descritivo).
                val (closedCandles, _) = ClosedCandles.split(dedupedCandles)
                val newClosed = sequenceTracker.observe(closedCandles)
                if (closedCandles.isNotEmpty()) {
                    consistency.observe(stable, sequenceTracker.closedIndex,
                        closedCandles.last().close)
                }
            }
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
                                    }
            }
            // Recalcula a previsão com o candle mais à direita ainda em formação.
            // Antes, só os candles fechados entravam no preditor: durante todo o
            // candle atual os dados ficavam iguais e o mesmo sinal parecia travado.
            // Agora cada quadro novo atualiza OHLC do candle em formação e permite
            // encerrar/ajustar a previsão conforme o preço realmente se movimenta.
            val predictorCandles = dedupedCandles
            // O BOT só pode marcar COMPRA/VENDA quando o candle em formação
            // confirma a mesma direção. Se o movimento atual estiver neutro
            // ou contrário, a hipótese vira AGUARDAR antes de entrar no ciclo.
            // Isso impede exibir VENDA enquanto a leitura atual está neutra/subindo.
            // Se o candle em formação estiver neutro (cores equilibradas na
            // captura), usa o candle direcional mais recente entre os cinco
            // últimos. Um único candle neutro não apaga a leitura do gráfico.
            val recentDirectional = predictorCandles.asReversed()
                .take(5)
                .firstOrNull { it.direction != CandleDirection.NEUTRO }
                ?.direction
            val liveDirection = reading.forming?.direction
                ?.takeIf { it != CandleDirection.NEUTRO }
                ?: recentDirectional
            // O BOT recebe a tendência geral (Reading) e o movimento atual em cada quadro.
            // Se a linha de preço ainda não forneceu direção, usa a direção visual dos candles.
            val internalMoveRaw = if (!heldLastValid && predictorCandles.size >= 9) {
                NextMovePredictor.evaluateForCandidate(predictorCandles, reading)
            } else {
                NextMovePrediction(NextMove.AGUARDAR, 0,
                    listOf(if (heldLastValid) "Captura sem atualização válida" else "Aguardando candles suficientes"),
                    "A hipótese silenciosa ainda não tem dados suficientes.")
            }
            val internalMove = internalMoveRaw
            // Nova leitura mais exigente no preço atual, antes de publicar.
            val nextMoveRaw = if (!heldLastValid && predictorCandles.size >= 9) {
                NextMovePredictor.evaluate(predictorCandles, reading)
            } else internalMove
            val nextMove = nextMoveRaw
            if (calibrationDone != null) signalCycle.reset()
            // O ciclo continua mesmo quando a linha de preço não é detectada:
            // usa o fechamento do último candle como referência de validação.
            val signalEvent = if (!heldLastValid && predictorCandles.size >= 9) {
                signalCycle.update(internalMove, nextMove, predictorCandles, now,
                    livePriceLine?.normalizedPrice)
            } else null
            if (activeMarkerUntilElapsed != 0L &&
                SystemClock.elapsedRealtime() >= activeMarkerUntilElapsed) {
                activeMarkerUntilElapsed = 0L
                activeMarkerEntryY = null
                markerRegionFraction = null
                markerCurrentY = null; markerGate = null; markerLineRegion = null
                mainHandler.post { overlay?.clearBotMarker() }
                // Contagem encerrada: só agora o placar pode mudar.
                flushPendingScore()
            }
            val analysisStage = signalCycle.progressMessage(internalMove, now, nextMove)
            if (analysisStage != null) {
                mainHandler.post { overlay?.setAnalysisProgress(analysisStage) }
            }
            signalEvent?.let { event ->
                recordBotAccuracy(event.type)
                val direction = event.direction?.name ?: "—"
                LogStore.log("sinal", when (event.type) {
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_STARTED ->
                        "previsão interna silenciosa iniciada: direção=${direction} âncora=${event.anchor} margem=${event.threshold}"
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_MISSED ->
                        "previsão interna não confirmou: direção=${direction} âncora=${event.anchor} preço=${event.price}"
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_TIMED_OUT ->
                        "previsão interna expirou sem confirmação: direção=${direction} âncora=${event.anchor} preço=${event.price}"
                    com.iutraderai.analysis.SignalCycleController.EventType.BOT_APPROVED ->
                        "previsão interna aprovada; iniciando uma nova previsão para o usuário"
                    com.iutraderai.analysis.SignalCycleController.EventType.SIGNAL_PUBLISHED ->
                        "sinal público por 3 segundos: direção=${direction} âncora=${event.anchor} preçoAtual=${event.price}"
                    com.iutraderai.analysis.SignalCycleController.EventType.SIGNAL_EXPIRED ->
                        "sinal público expirou; novo ciclo silencioso liberado"
                    com.iutraderai.analysis.SignalCycleController.EventType.VALIDATED_WITHOUT_SIGNAL ->
                        "movimento interno confirmou, mas a análise atual não manteve a direção; nenhum sinal publicado"
                })
                when (event.type) {
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_STARTED -> {
                        // TRAVA (1.22): se já há linha congelada nos 30s, um
                        // novo início NÃO recaptura Y, NÃO redesenha, NÃO
                        // apaga e NÃO reinicia o prazo. Apertar botão na
                        // plataforma muda a cena -> recalibragem -> reset do
                        // ciclo -> novo CANDIDATE_STARTED em outro Y: era
                        // esse o pulo. Só marca de novo após expirar.
                        val frozen = SystemClock.elapsedRealtime() < activeMarkerUntilElapsed ||
                            overlay?.isBotMarkerFrozen() == true
                        if (!frozen) {
                            val entryY = livePriceLine?.y
                            if (entryY != null) {
                                activeMarkerEntryY = entryY
                                markerRegionFraction = det.chartRegion
                                    ?.takeIf { it.height > 1 }
                                    ?.let { (entryY - it.top).toDouble() / it.height }
                                markerCurrentY = entryY.toDouble()
                                markerGate = det.chartRegion
                                    ?.takeIf { it.height > 1 }
                                    ?.let { chart ->
                                        markerRegionFraction?.let { frac ->
                                            MarkerRegionGate(chart, frac)
                                        }
                                    }
                                activeMarkerUntilElapsed =
                                    SystemClock.elapsedRealtime() + 30_000L
                                // 1.26: segmento só sobre a área dos
                                // candles (+ folga até a escala), nunca
                                // atravessando a tela/janelinha/botões.
                                val region = det.chartRegion?.let { chart ->
                                    if (dedupedCandles.isEmpty()) chart else {
                                        val first = dedupedCandles.minOf { it.centerX - it.widthPx / 2 }
                                        val last = dedupedCandles.maxOf { it.centerX + it.widthPx / 2 }
                                        com.iutraderai.analysis.RectPx(
                                            maxOf(chart.left, first),
                                            chart.top,
                                            minOf(chart.right, last + (w * 0.08).toInt()),
                                            chart.bottom)
                                    }
                                }
                                markerLineRegion = region
                                mainHandler.post {
                                    overlay?.showBotMarkerAtY(entryY, region, 30_000L, w, h)
                                }
                            }
                            // Sem linha de preço neste quadro: não desenha e
                            // NÃO apaga nada (não há linha congelada aqui).
                        }
                    }
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_MISSED ->
                        mainHandler.post { overlay?.showCycleResult("PREVISÃO NÃO CONFIRMADA\nO preço se moveu contra a hipótese.") }
                    com.iutraderai.analysis.SignalCycleController.EventType.CANDIDATE_TIMED_OUT ->
                        mainHandler.post { overlay?.showCycleResult("TEMPO ENCERRADO\nO movimento não confirmou em 30 segundos.") }
                    com.iutraderai.analysis.SignalCycleController.EventType.BOT_APPROVED ->
                        mainHandler.post {
                            val label = if (event.direction == NextMove.SUBIR) "COMPRA / SUBIDA" else "VENDA / DESCIDA"
                            overlay?.showCycleResult("PREVISÃO DO BOT APROVADA\n$label — gerando sua previsão.", 1_000L)
                        }
                    com.iutraderai.analysis.SignalCycleController.EventType.SIGNAL_PUBLISHED ->
                        mainHandler.post { event.prediction?.let { overlay?.setNextMove(it) } }
                    com.iutraderai.analysis.SignalCycleController.EventType.SIGNAL_EXPIRED ->
                        mainHandler.post { overlay?.clearNextMove() }
                    com.iutraderai.analysis.SignalCycleController.EventType.VALIDATED_WITHOUT_SIGNAL ->
                        mainHandler.post { overlay?.showCycleResult("BOT APROVADO\nSem entrada clara agora. Analisando novamente.", 1_400L) }
                    else -> Unit
                }
            }
            // Linha FIXA no Y da compra (1.27): não segue preço,
            // candle novo nem gráfico andando. Só reposiciona se a
            // região/escala mudar muito e de forma sustentada
            // (zoom/rolagem manual dele). Na dúvida, não move.
            if (activeMarkerUntilElapsed != 0L &&
                SystemClock.elapsedRealtime() < activeMarkerUntilElapsed) {
                val next = markerGate?.update(det.chartRegion)
                if (next != null) {
                    markerCurrentY = next
                    val region = markerLineRegion
                    val yInt = kotlin.math.round(next).toInt()
                    mainHandler.post {
                        overlay?.moveBotMarkerToCaptureY(yInt, region, w, h)
                    }
                }
            }
            val ms = (System.nanoTime() - t0) / 1_000_000
            history.add(reading)
            lastReading = reading
            lastSummary = reading.summary


            // Telinha em tempo real a cada quadro, por subsample direto
            // dos pixels (sem Bitmap full-res + redução).
            val thumbW = 440
            val thumbH = (thumbW.toFloat() * h / w).toInt().coerceAtLeast(1)
            var thumbPixels = reusableThumb
            if (thumbPixels == null || thumbPixels.size < thumbW * thumbH) {
                thumbPixels = IntArray(thumbW * thumbH); reusableThumb = thumbPixels
            }
            for (ty in 0 until thumbH) {
                val sy = ty * h / thumbH
                val srcOff = sy * w
                val dstOff = ty * thumbW
                for (tx in 0 until thumbW) {
                    thumbPixels[dstOff + tx] = frame.pixels[srcOff + tx * w / thumbW]
                }
            }
            val thumb = Bitmap.createBitmap(thumbPixels, thumbW, thumbH, Bitmap.Config.ARGB_8888)
            mainHandler.post {
                // Tendencia/Leitura/Confirmacao em tempo real, a cada quadro.
                overlay?.setReading(reading.trend, reading.provisional,
                    displayCandles, det.coloredColumns, det.rejectedGroups, w, h,
                    reading.strength, reading.confluenceVotes, reading.confidence,
                    reading.detailLine(),
                    currentMovementDirection,
                    // Só exibição na janelinha; NÃO vai pro bot.
                    DetailedTrendDisplay.describe(dedupedCandles))
                calibrationDone?.let { (_, auto) ->
                    overlay?.showCalibrationDone(det.candles.size,
                        det.chartRegion?.let { "${it.width}x${it.height}" } ?: "não detectada", auto)
                }
                // Não exibe aviso pedindo para mover a janela: a leitura anterior
                // é mantida silenciosamente quando o overlay cobre parte do gráfico.
                overlay?.setPreview(thumb)
            }
        } catch (t: Throwable) {
            LogStore.logError("captura", "erro processando quadro", t)
        } finally {
            image.close()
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

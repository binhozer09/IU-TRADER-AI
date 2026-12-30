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
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import com.iutraderai.analysis.AnalysisEngine
import com.iutraderai.analysis.CandleCentralAnalyzer
import com.iutraderai.analysis.OutcomeLearningEngine
import com.iutraderai.analysis.OutcomeLearningSnapshot
import com.iutraderai.analysis.OutcomeLearningSample
import com.iutraderai.analysis.LivePriceLineDetector
import com.iutraderai.analysis.CandleDedup
import com.iutraderai.analysis.ClosedCandles
import com.iutraderai.analysis.CandleSequenceTracker
import com.iutraderai.analysis.ConsistencyTracker
import com.iutraderai.analysis.StrengthSmoother
import com.iutraderai.analysis.CandleDetector
import com.iutraderai.analysis.DetailedTrendDisplay
import com.iutraderai.analysis.PriceLineDisplay
import com.iutraderai.analysis.TenReadingsDisplay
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
 *   da tela na nova orientação, ela é reposicionada/reexibida.
 * - Se o sistema encerrar a MediaProjection, a janela NÃO some: fica
 *   visível avisando o motivo; só fecha pelo botão X ou pelo PARAR CAPTURA.
 * - onTaskRemoved não encerra nada (stopWithTask=false no manifest) e
 *   wake lock parcial durante a captura contra limpeza agressiva (MIUI).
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
    // Marcador visual (1.29 DEFINITIVO): o Y da compra é capturado
    // UMA vez e a janela da linha nasce nesse pixel absoluto da tela.
    // Durante os 30s NADA reposiciona: sem gate de região, sem
    // fração da região, sem âncora em candle, sem exceção de zoom.
    // (O gate da 1.27 era a causa da linha subir junto: a região
    // detectada é a caixa dos candles coloridos, que cresce/sobe
    // com o preço; passava de 10% sustentado, o gate disparava e
    // recalculava o Y pela fração, repetindo a cada nova subida.)
    // A linha só some ao expirar e só volta numa nova entrada.
    private var activeMarkerEntryY: Int? = null
    // 1.32: direção comprada do ciclo da linha roxa e último Y da
    // linha de preço ao vivo, pra decidir o placar SÓ no fim da
    // contagem: SUBIR + terminou acima da linha = acerto, abaixo =
    // erro; DESCER + terminou abaixo = acerto, acima = erro.
    private var activeMarkerDirectionUp: Boolean? = null
    private var lastPriceLineY: Int? = null
    // Mesmo relógio da trava na OverlayWindow (elapsedRealtime).
    private var activeMarkerUntilElapsed = 0L
    private var reusablePixels: IntArray? = null
    private var reusableThumb: IntArray? = null
    private var reusableThumbBitmap: Bitmap? = null
    // 1.61: coalescência de posts pra tela. Com o pipeline rápido da
    // 1.60, postar espelho+leitura a cada quadro inundava a fila da
    // thread principal: a janela mostrava leitura VELHA (Alta antiga,
    // SEM MOVIMENTO) enquanto o gráfico já descia. Agora só um post
    // de cada tipo fica pendente e ele sempre mostra o valor mais novo.
    private val previewPostPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val readingPostPending = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var latestReadingPost: (() -> Unit)? = null
    @Volatile private var botCorrectCount = 0
    @Volatile private var botWrongCount = 0
    // Movimento atual independente do BOT: acompanha somente a linha de preço ao vivo.
    private var movementReferenceY: Int? = null
    private var currentMovementDirection: CandleDirection? = null
    // 1.30: leitura da linha de preço SÓ pra exibição na janelinha
    // (igual ao detalhe de tendência). Não alimenta o bot nem muda
    // tendência geral/movimento atual.
    private val priceLineDisplay = PriceLineDisplay()
    private var movementLastChangedAt = 0L

    // 1.32: placar decidido SÓ no fim da contagem, pela posição
    // final do preço em relação à linha roxa congelada + direção
    // comprada (ver ScoreGate.isHit e o bloco de expiração do
    // marcador). Antes o desfecho vinha dos eventos do ciclo no
    // meio do caminho (aprovado ao cruzar um limiar, perdido ao
    // invalidar, timeout com limiar menor, âncora reescalada) —
    // por isso terminava acima da linha e contava erro, e
    // vice-versa. Um resultado por ciclo, +1, um lado só.
    private val scoreGate = ScoreGate()
    // Memória persistente de resultados: o contexto é congelado na entrada
    // e só é aprendido quando a contagem termina e o ScoreGate confirma o placar.
    private var pendingLearningSnapshot: OutcomeLearningSnapshot? = null
    private val outcomeLearningHistory: MutableList<OutcomeLearningSample> by lazy {
        loadOutcomeLearningHistory()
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
                    } else if (!ov.isAttached()) {
                        ov.show()
                    } else {
                        ov.ensureVisible("vigia")
                    }
                }
            } catch (t: Throwable) {
            }
            // Analise parou? Registra o motivo provavel uma vez por episodio.
            if (projectionAlive && lastProcessedAt > 0) {
                val idle = System.currentTimeMillis() - lastProcessedAt
                if (idle > 6000 && !stallLogged) {
                    stallLogged = true
                }
            }
            mainHandler.postDelayed(this, 2500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture("parada pelo usuário (PARAR CAPTURA)")
            return START_NOT_STICKY
        }
        // Foreground PRIMEIRO, sempre, mesmo em caminho de erro: quem chamou
        // startForegroundService exige startForeground em poucos segundos.
        try {
            startForegroundWithNotification("Captura de tela ativa para análise do gráfico")
        } catch (t: Throwable) {
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data == null) {
            stopCapture("sem autorização de captura")
            return START_NOT_STICKY
        }
        if (projectionAlive) {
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
                thread = HandlerThread("iu-capture", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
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
        } catch (t: Throwable) {
            mainHandler.post {
                overlay?.setStatus("Falha ao iniciar a captura: ${t.message}")
            }
            // Mantém janela/serviço para o usuário ver o erro; não some.
            running = false
            projectionAlive = false
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleResizeCheck("configChanged")
        mainHandler.postDelayed({ overlay?.ensureVisible("rotação") }, 350)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Não encerra: a janela e a captura continuam com o app fora dos recentes.
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
    }

    /**
     * Pede recalibragem de verdade: limpa leitura anterior/estabilidade,
     * forca o proximo quadro (sem esperar o intervalo normal) a detectar
     * a regiao do grafico do zero e mostra feedback na janela. Motivo
     * (manual ou mudanca detectada) vai para o log.
     */
    private fun requestCalibration(reason: String, auto: Boolean) {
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
            // Fila mínima: 1 quadro em processamento + 1 chegando; o
            // acquireLatestImage sempre pega o mais novo, sem fila velha.
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
            val vd = virtualDisplay
            if (vd == null) {
                virtualDisplay = projection?.createVirtualDisplay(
                    "IU-TRADER-AI", w, h, densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, handler
                ) ?: throw IllegalStateException("createVirtualDisplay retornou null (projeção morta?)")
            } else {
                vd.resize(w, h, densityDpi)
                vd.surface = reader.surface
            }
            val old = imageReader
            imageReader = reader
            captureW = w; captureH = h
            try { old?.close() } catch (_: Throwable) { }
        } catch (t: Throwable) {
            mainHandler.post {
                overlay?.setStatus("Erro ao ajustar captura ${w}x$h: ${t.message}")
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
             null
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
            if (plane == null) {  return }
            val w = image.width; val h = image.height
            val frame = FrameBuffer.toArgb(plane.buffer, w, h, plane.pixelStride, plane.rowStride,
                rawRgba = true, reuse = reusablePixels) { msg ->
                } ?: return
            reusablePixels = frame.pixels

            // ESPELHO PRIMEIRO (tempo real): a telinha é publicada logo
            // após a cópia do quadro, sem esperar detecção/análise/bot.
            // Miniatura no tamanho real da prévia (84x52dp), bitmap
            // reutilizado, troca R/B só nos pixels da miniatura.
            val thumbW = 224
            val thumbH = (thumbW.toFloat() * h / w).toInt().coerceAtLeast(1)
            var thumbPixels = reusableThumb
            if (thumbPixels == null || thumbPixels.size < thumbW * thumbH) {
                thumbPixels = IntArray(thumbW * thumbH); reusableThumb = thumbPixels
            }
            for (ty in 0 until thumbH) {
                val srcOff = (ty * h / thumbH) * w
                val dstOff = ty * thumbW
                for (tx in 0 until thumbW) {
                    var v = frame.pixels[srcOff + tx * w / thumbW]
                    if (frame.rbSwapped) {
                        v = (v and 0xFF00FF00.toInt()) or
                            ((v shr 16) and 0xFF) or ((v and 0xFF) shl 16)
                    }
                    thumbPixels[dstOff + tx] = v
                }
            }
            var thumbBitmap = reusableThumbBitmap
            if (thumbBitmap == null || thumbBitmap.width != thumbW || thumbBitmap.height != thumbH) {
                thumbBitmap = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.ARGB_8888)
                reusableThumbBitmap = thumbBitmap
            }
            thumbBitmap.setPixels(thumbPixels, 0, thumbW, 0, 0, thumbW, thumbH)
            val thumb = thumbBitmap
            if (previewPostPending.compareAndSet(false, true)) {
                mainHandler.post {
                    previewPostPending.set(false)
                    overlay?.setPreview(thumb)
                }
            }

            val exclude = overlay?.let { ov -> listOfNotNull(ov.boundsOnScreen(), ov.botMarkerBoundsOnScreen()) } ?: emptyList()
            val t0 = System.nanoTime()
            stallLogged = false
            val det = CandleDetector.detect(frame.pixels, w, h, exclude, rbSwapped = frame.rbSwapped)
            val livePriceLine = LivePriceLineDetector.detect(frame.pixels, w, h, det.chartRegion, exclude)
            // Só exibição: registra a posição da linha pra descrever
            // na janelinha. Não entra em tendência/movimento/bot.
            livePriceLine?.takeIf { it.confidence >= 0.15 }?.let { line ->
                lastPriceLineY = line.y
                if (h > 0) priceLineDisplay.onSample(now, line.y.toDouble() / h)
            }
            if (activeMarkerUntilElapsed != 0L &&
                SystemClock.elapsedRealtime() >= activeMarkerUntilElapsed) {
                // 1.32: contagem encerrada — o placar é decidido
                // AGORA, pela posição final do preço vs linha roxa
                // congelada + direção comprada (ScoreGate.isHit).
                // Eventos do ciclo no meio do caminho (aprovado/
                // perdido/timeout) não contam mais: preço que cruzou
                // a favor e voltou conta pelo fim, e vice-versa.
                val entryY = activeMarkerEntryY
                val directionUp = activeMarkerDirectionUp
                val finalY = lastPriceLineY
                activeMarkerUntilElapsed = 0L
                activeMarkerEntryY = null
                activeMarkerDirectionUp = null
                mainHandler.post { overlay?.clearBotMarker() }
                val learningSnapshot = pendingLearningSnapshot
                pendingLearningSnapshot = null
                if (entryY != null && directionUp != null && finalY != null) {
                    val hit = ScoreGate.isHit(directionUp, entryY, finalY)
                    val decision = if (hit) scoreGate.onHit() else scoreGate.onMiss()
                    if (decision != ScoreGate.Decision.IGNORE) {
                        if (hit) botCorrectCount++ else botWrongCount++
                        // Aprende somente depois do resultado definitivo da contagem.
                        // O contexto usado é o que foi congelado no momento da entrada.
                        learningSnapshot?.let { saveOutcomeLearning(it, hit) }
                        mainHandler.post {
                            overlay?.setBotAccuracy(botCorrectCount, botWrongCount)
                        }
                    }
                }
            }
            // Movimento atual calculado já no começo do quadro, direto da
            // linha de preço, sem esperar cena/análise/refinos (1.20).
            // Movimento pelos candles do quadro (sinal real); o preço
            // normalizado pela região detectada invertia quando o
            // gráfico rolava/reescalava (foto 30/12: caindo = SUBINDO).
            val candleMovement =
                com.iutraderai.analysis.MovementDirection.fromCandles(det.candles)
            if (candleMovement != null &&
                candleMovement != CandleDirection.NEUTRO) {
                // 1.61: quadro neutro isolado não apaga a direção; ela
                // só vira SEM MOVIMENTO no timeout abaixo.
                currentMovementDirection = candleMovement
                movementLastChangedAt = now
                livePriceLine?.let { movementReferenceY = it.y }
            } else {
                // 1.62: candle neutro/sem candles — tick da linha de
                // preço (Y absoluto; preço caindo = Y descendo = BAIXA).
                // 2px acumulados desde a referência já correm a direção;
                // salto grande é reescala/rolagem, só recentra.
                livePriceLine?.takeIf { it.confidence >= 0.15 }?.let { line ->
                    val reference = movementReferenceY
                    if (reference == null) {
                        movementReferenceY = line.y
                    } else {
                        val deltaY = line.y - reference
                        when {
                            kotlin.math.abs(deltaY) > 40 ->
                                movementReferenceY = line.y
                            kotlin.math.abs(deltaY) >= 2 -> {
                                currentMovementDirection = if (deltaY < 0)
                                    CandleDirection.ALTA else CandleDirection.BAIXA
                                movementReferenceY = line.y
                                movementLastChangedAt = now
                            }
                        }
                    }
                }
            }
            if (movementLastChangedAt > 0L && now - movementLastChangedAt >= 1_800L) {
                currentMovementDirection = CandleDirection.NEUTRO
                livePriceLine?.let { movementReferenceY = it.y }
                movementLastChangedAt = 0L
            }
            // Calibragem: manual pendente ou mudanca brusca de cena
            // (troca de grafico/timeframe) detectada entre quadros.
            val signature = SceneSignatures.from(frame.pixels, w, h, exclude, det, rbSwapped = frame.rbSwapped)
            var calibrationDone: Pair<String, Boolean>? = null
            val pending = pendingCalibration
            if (pending != null) {
                pendingCalibration = null
                sceneDetector.markCalibrated(signature, now)
                calibrationDone = pending to pendingCalibrationAuto
            } else {
                val change = sceneDetector.observe(signature, now)
                if (change != null) {
                    lastValidReading = null; lastValidCandles = 0; lastValidAt = 0
                    stabilizer.reset(); readingStability.reset(); smarter.reset()
        consistency.reset(); sequenceTracker.reset(); strengthSmoother.reset()
                    calibrationDone = "mudanca detectada ($change)" to true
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
            // TENDÊNCIA/MOVIMENTO JÁ: publica a leitura assim que ela
            // sai, sem esperar dez leituras/preditor/ciclo do bot.
            run {
                val r = reading; val dc = displayCandles
                val mv = currentMovementDirection; val cd = calibrationDone
                val cc = det.coloredColumns; val rg = det.rejectedGroups
                val candleTotal = det.candles.size
                val regionLabel = det.chartRegion?.let { "${it.width}x${it.height}" } ?: "não detectada"
                latestReadingPost = {
                    overlay?.setReading(r.trend, r.provisional,
                        dc, cc, rg, w, h,
                        r.strength, r.confluenceVotes, r.confidence,
                        "", mv, "")
                    cd?.let { (_, auto) ->
                        overlay?.showCalibrationDone(candleTotal, regionLabel, auto)
                    }
                }
                if (readingPostPending.compareAndSet(false, true)) {
                    mainHandler.post {
                        readingPostPending.set(false)
                        latestReadingPost?.invoke()
                    }
                }
            }
            // O preditor mantém o motor completo: candles fechados e em formação,
            // indicadores e leitura Expert. As dez leituras adicionais entram como
            // confirmação independente; o analisador técnico removido da janela
            // (DetailedTrendDisplay) não é calculado nem alimenta o bot.
            val predictorCandles = dedupedCandles
            val tenReadingSignals = TenReadingsDisplay.analyze(predictorCandles)
            val closedForLearning = ClosedCandles.split(predictorCandles).first
            val learningAssessment = CandleCentralAnalyzer.analyze(closedForLearning)
            val currentLearningSnapshot = if (learningAssessment.direction != NextMove.AGUARDAR) {
                OutcomeLearningSnapshot(
                    direction = learningAssessment.direction,
                    score = learningAssessment.score,
                    momentum = learningAssessment.momentum,
                    anatomy = learningAssessment.anatomy,
                    structure = learningAssessment.structure,
                    acceleration = learningAssessment.acceleration,
                    strength = learningAssessment.strength,
                    confidence = learningAssessment.confidence
                )
            } else null
            val learningAdjustment = currentLearningSnapshot?.let {
                OutcomeLearningEngine.adjustment(it, outcomeLearningHistory)
            } ?: 0.0
            val internalMove = if (!heldLastValid && predictorCandles.size >= 9) {
                NextMovePredictor.evaluateForCandidate(
                    predictorCandles, reading, tenReadingSignals, learningAdjustment
                )
            } else {
                NextMovePrediction(NextMove.AGUARDAR, 0,
                    listOf(if (heldLastValid) "Captura sem atualização válida" else "Aguardando candles suficientes"),
                    "A hipótese silenciosa ainda não tem dados suficientes.")
            }
            // Segunda avaliação mais exigente antes de publicar o sinal.
            val nextMove = if (!heldLastValid && predictorCandles.size >= 9) {
                NextMovePredictor.evaluate(predictorCandles, reading, tenReadingSignals, learningAdjustment)
            } else internalMove
            if (calibrationDone != null) signalCycle.reset()
            // O ciclo continua mesmo quando a linha de preço não é detectada:
            // usa o fechamento do último candle como referência de validação.
            val signalEvent = if (!heldLastValid && predictorCandles.size >= 9) {
                signalCycle.update(internalMove, nextMove, predictorCandles, now,
                    livePriceLine?.normalizedPrice)
            } else null
            val analysisStage = signalCycle.progressMessage(internalMove, now, nextMove)
            if (analysisStage != null) {
                mainHandler.post { overlay?.setAnalysisProgress(analysisStage) }
            }
            signalEvent?.let { event ->
                // 1.32: placar NÃO sai dos eventos do ciclo
                // (aprovado/perdido/timeout no meio do caminho);
                // sai só no fim da contagem, acima.
                val direction = event.direction?.name ?: "—"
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
                            // Novo ciclo: libera um único placar pra ele.
                            scoreGate.onCycleStarted()
                            val entryY = livePriceLine?.y
                            if (entryY != null) {
                                activeMarkerEntryY = entryY
                                activeMarkerDirectionUp =
                                    event.direction == NextMove.SUBIR
                                pendingLearningSnapshot = null
                                if (event.direction == NextMove.SUBIR ||
                                    event.direction == NextMove.DESCER) {
                                    pendingLearningSnapshot = OutcomeLearningSnapshot(
                                        direction = event.direction!!,
                                        score = learningAssessment.score,
                                        momentum = learningAssessment.momentum,
                                        anatomy = learningAssessment.anatomy,
                                        structure = learningAssessment.structure,
                                        acceleration = learningAssessment.acceleration,
                                        strength = learningAssessment.strength,
                                        confidence = learningAssessment.confidence
                                    )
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
            // Linha roxa durante a contagem (1.29): ZERO
            // reposicionamento. Nenhum código aqui lê região, preço
            // ou candle pra mexer na janela da linha; ela fica no
            // pixel da compra até expirar (clearBotMarker no fim
            // dos 30s, acima) e só volta numa nova entrada.
            val ms = (System.nanoTime() - t0) / 1_000_000
            history.add(reading)
            lastReading = reading
            lastSummary = reading.summary


        } catch (t: Throwable) {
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
        } catch (t: Throwable) {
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
        projectionAlive = false
        try { virtualDisplay?.release() } catch (t: Throwable) {
        }
        try { imageReader?.close() } catch (_: Throwable) { }
        try { projection?.stop() } catch (_: Throwable) { }
        virtualDisplay = null; imageReader = null; projection = null
        captureW = 0; captureH = 0
    }

    private fun stopCapture(reason: String) {
        if (stopped) {
            return
        }
        stopped = true; running = false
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

    private fun loadOutcomeLearningHistory(): MutableList<OutcomeLearningSample> {
        val history = mutableListOf<OutcomeLearningSample>()
        return try {
            val raw = getSharedPreferences("iu_trader_ai_outcome_learning", Context.MODE_PRIVATE)
                .getString("samples", "[]") ?: "[]"
            val array = org.json.JSONArray(raw)
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val direction = runCatching {
                    NextMove.valueOf(item.optString("direction"))
                }.getOrNull() ?: continue
                if (direction == NextMove.AGUARDAR) continue
                val snapshot = OutcomeLearningSnapshot(
                    direction = direction,
                    score = item.optDouble("score", 0.0),
                    momentum = item.optDouble("momentum", 0.0),
                    anatomy = item.optDouble("anatomy", 0.0),
                    structure = item.optDouble("structure", 0.0),
                    acceleration = item.optDouble("acceleration", 0.0),
                    strength = item.optInt("strength", 0),
                    confidence = item.optDouble("confidence", 0.0)
                )
                history += OutcomeLearningSample(snapshot, item.optBoolean("correct", false))
            }
            history.takeLast(OutcomeLearningEngine.MAX_SAMPLES).toMutableList()
        } catch (_: Throwable) {
            mutableListOf()
        }
    }

    /** Persiste um exemplo somente após o ScoreGate confirmar o resultado final. */
    private fun saveOutcomeLearning(snapshot: OutcomeLearningSnapshot, wasCorrect: Boolean) {
        val updated = OutcomeLearningEngine.append(outcomeLearningHistory, snapshot, wasCorrect)
        outcomeLearningHistory.clear()
        outcomeLearningHistory.addAll(updated)
        val array = org.json.JSONArray()
        updated.forEach { sample ->
            val s = sample.snapshot
            array.put(org.json.JSONObject()
                .put("direction", s.direction.name)
                .put("score", s.score)
                .put("momentum", s.momentum)
                .put("anatomy", s.anatomy)
                .put("structure", s.structure)
                .put("acceleration", s.acceleration)
                .put("strength", s.strength)
                .put("confidence", s.confidence)
                .put("correct", sample.wasCorrect))
        }
        getSharedPreferences("iu_trader_ai_outcome_learning", Context.MODE_PRIVATE)
            .edit().putString("samples", array.toString()).apply()
    }

    override fun onDestroy() {
        if (!stopped) stopCapture("serviço destruído pelo sistema")
        super.onDestroy()
    }
}

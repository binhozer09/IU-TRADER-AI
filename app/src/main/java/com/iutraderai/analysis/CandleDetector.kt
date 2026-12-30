package com.iutraderai.analysis

import kotlin.math.max
import kotlin.math.min

/**
 * Detecção de candles a partir dos pixels capturados.
 *
 * Correções acumuladas:
 * 1. A região analisada é calibrada automaticamente para a área densa de
 *    candles, e qualquer retângulo excluído (a própria janela flutuante)
 *    é ignorado pixel a pixel — a janela nunca entra na análise. Se a
 *    janela cobre metade do gráfico, as faixas visíveis restantes são
 *    fundidas e a leitura usa os candles fora dela.
 * 2. Candles adjacentes são separados por VALES de densidade: entre dois
 *    corpos há colunas de pavio/fundo com contagem muito menor. Agrupar
 *    apenas colunas contíguas com algum pixel colorido funde a fileira
 *    inteira em poucos grupos gigantes; aqui o corte é feito nos vales.
 * 3. Blocos sólidos de UI (botões grandes verdes/vermelhos da plataforma,
 *    barra vertical de %) são mascarados ANTES da calibragem: sem isso,
 *    em timeframe curto (10s/15s), os candles largos e espaçados têm
 *    vãos > 24px, a faixa do gráfico fragmenta e a faixa sólida dos
 *    botões CALL/PUT vence a calibragem — resultado relatado no print
 *    de 2026-12-28: 911 colunas coloridas, 6 segmentos rejeitados,
 *    0 candles válidos com candles grandes visíveis na tela.
 * 4. Critérios de largura/altura/total aceitam candle largo de
 *    timeframe curto e doji curto; se mesmo assim vierem < 3 candles,
 *    uma segunda passada relaxada tenta de novo antes de desistir.
 */
object CandleDetector {

    private const val COLOR_MARGIN = 28
    private const val MIN_COLUMN_PIXELS = 3

    // Mapa de cor reutilizado: cada pixel é classificado UMA vez por
    // quadro (0=nada, 1=verde, 2=vermelho) e reaproveitado na
    // calibragem/extração, em vez de reclassificar a cada passada.
    private var classMap = ByteArray(0)
    // Buffers de contagem reutilizados entre quadros (sem alocação por quadro).
    private var greenColBuf = IntArray(0)
    private var redColBuf = IntArray(0)
    private var greenRowBuf = IntArray(0)
    private var redRowBuf = IntArray(0)
    private var colTopBuf = IntArray(0)
    private var colBottomBuf = IntArray(0)

    /** Intervalos de x excluídos numa linha (pré-computados, sem
     *  testar cada retângulo em cada pixel). */
    internal fun rowIntervals(exclude: List<RectPx>, y: Int, width: Int): List<IntRange> {
        if (exclude.isEmpty()) return emptyList()
        val out = ArrayList<IntRange>(exclude.size)
        for (r in exclude) {
            if (y >= r.top && y < r.bottom) {
                val l = r.left.coerceIn(0, width)
                val rr = r.right.coerceIn(0, width)
                if (rr > l) out.add(l until rr)
            }
        }
        return out
    }

    fun isGreen(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return g > 70 && g - r > COLOR_MARGIN && g - b > COLOR_MARGIN
    }

    fun isRed(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return r > 70 && r - g > COLOR_MARGIN && r - b > COLOR_MARGIN
    }

    /**
     * @param pixels ARGB, linha a linha, tamanho width*height.
     * @param exclude retângulos ignorados (janela flutuante).
     */
    fun detect(pixels: IntArray, width: Int, height: Int, exclude: List<RectPx> = emptyList(), rbSwapped: Boolean = false): DetectionResult {
        require(width > 0 && height > 0) { "dimensões inválidas: ${width}x$height" }
        require(pixels.size >= width * height) { "buffer menor que width*height" }

        // Contagem por coluna/linha de pixels verdes/vermelhos (fora das exclusões).
        if (greenColBuf.size < width) {
            greenColBuf = IntArray(width); redColBuf = IntArray(width)
            colTopBuf = IntArray(width); colBottomBuf = IntArray(width)
        }
        if (greenRowBuf.size < height) {
            greenRowBuf = IntArray(height); redRowBuf = IntArray(height)
        }
        val greenCol = greenColBuf; val redCol = redColBuf
        val greenRow = greenRowBuf; val redRow = redRowBuf
        val colTop = colTopBuf; val colBottom = colBottomBuf
        greenCol.fill(0, 0, width); redCol.fill(0, 0, width)
        greenRow.fill(0, 0, height); redRow.fill(0, 0, height)
        colTop.fill(Int.MAX_VALUE, 0, width); colBottom.fill(-1, 0, width)
        if (classMap.size < width * height) classMap = ByteArray(width * height)
        val cls = classMap
        var analyzed = 0L
        for (y in 0 until height) {
            val rowOff = y * width
            val intervals = rowIntervals(exclude, y, width)
            var iv = 0
            for (x in 0 until width) {
                while (iv < intervals.size && x >= intervals[iv].last + 1) iv++
                if (iv < intervals.size && x >= intervals[iv].first) {
                    cls[rowOff + x] = 0; continue
                }
                analyzed++
                val p = pixels[rowOff + x]
                // Uma extração de canais por pixel. Com rbSwapped o
                // vermelho está no canal baixo (cópia crua RGBA sem a
                // passada de troca R/B em tela cheia); o verde é igual.
                val cHi = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val cLo = p and 0xFF
                val redCh = if (rbSwapped) cLo else cHi
                val blueCh = if (rbSwapped) cHi else cLo
                if (g > 70 && g - redCh > COLOR_MARGIN && g - blueCh > COLOR_MARGIN) {
                    cls[rowOff + x] = 1; greenCol[x]++; greenRow[y]++
                } else if (redCh > 70 && redCh - g > COLOR_MARGIN && redCh - blueCh > COLOR_MARGIN) {
                    cls[rowOff + x] = 2; redCol[x]++; redRow[y]++
                } else { cls[rowOff + x] = 0; continue }
                if (y < colTop[x]) colTop[x] = y
                if (y > colBottom[x]) colBottom[x] = y
            }
        }
        val totalCol = IntArray(width) { greenCol[it] + redCol[it] }
        val coloredColumns = totalCol.count { it >= MIN_COLUMN_PIXELS }
        if (coloredColumns < 6) {
            return DetectionResult(emptyList(), null, coloredColumns, analyzed, 0,
                listOf("colunas coloridas insuficientes: $coloredColumns"))
        }

        // Máscara de UI sólida: botões CALL/PUT e barra vertical de %.
        val masked = uiMask(totalCol, width, height, colTop, colBottom)
        val maskedCount = masked.count { it }

        val (region, rowMasked) = calibrate(cls, totalCol, masked, width, height, exclude)
            ?: return DetectionResult(emptyList(), null, coloredColumns, analyzed, 0,
                listOf("calibragem automática não encontrou região de gráfico",
                    "colunas de UI mascaradas=$maskedCount"))

        val first = extract(cls, width, region, masked, rowMasked, exclude, relaxed = false)
        if (first.candles.size >= 3) {
            return DetectionResult(first.candles, region, coloredColumns, analyzed,
                first.rejected, first.reasons + "colunas de UI mascaradas=$maskedCount")
        }
        // Poucos/nenhum candle: segunda passada relaxada (vale mais baixo,
        // total/altura mínimos menores) antes de mostrar leitura vazia.
        val second = extract(cls, width, region, masked, rowMasked, exclude, relaxed = true)
        val best = if (second.candles.size > first.candles.size) second else first
        return DetectionResult(best.candles, region, coloredColumns, analyzed,
            best.rejected,
            best.reasons + listOf(
                "colunas de UI mascaradas=$maskedCount",
                "passada relaxada: ${first.candles.size} -> ${second.candles.size} candles"))
    }

    private class Extracted(val candles: List<Candle>, val rejected: Int, val reasons: List<String>)

    private fun extract(cls: ByteArray, width: Int, region: RectPx,
                        masked: BooleanArray, rowMasked: BooleanArray, exclude: List<RectPx>,
                        relaxed: Boolean): Extracted {
        // Densidade por coluna restrita à região calibrada.
        val density = IntArray(width)
        for (x in region.left until region.right) {
            if (masked[x]) continue
            var c = 0
            for (y in region.top until region.bottom) {
                if (rowMasked[y]) continue
                if (cls[y * width + x].toInt() != 0) c++
            }
            density[x] = c
        }
        // Colunas quase da altura toda da região não são candle.
        for (x in region.left until region.right) {
            if (density[x] > region.height * 0.97) density[x] = 0
        }
        val rawGroups = splitByValleys(density, region, relaxed)
        // Grupo largo demais em relação aos vizinhos (candles fundidos) é
        // subdividido nos vales; candle largo legítimo de timeframe curto
        // tem vizinhos igualmente largos, então a mediana protege ele.
        val widths = rawGroups.map { it.second - it.first }.sorted()
        val medianW = if (widths.isEmpty()) 0 else widths[widths.size / 2]
        val maxGroupW = max(72, medianW * 3).coerceAtMost(220)
        val groups = rawGroups.flatMap { (l, r) -> splitWide(density, l, r, maxGroupW) }
        val candles = mutableListOf<Candle>()
        var rejected = 0
        val reasons = mutableListOf<String>()
        for ((gl, gr) in groups) {
            val candle = buildCandle(cls, width, region, gl, gr, masked, rowMasked, exclude, relaxed)
            if (candle == null) {
                rejected++
                reasons += "grupo x=$gl..$gr rejeitado (largura/altura/cor incompatível)"
            } else candles += candle
        }
        return Extracted(candles.sortedBy { it.centerX }, rejected, reasons)
    }

    /**
     * Colunas de UI sólida para mascarar:
     * - platô largo, denso e UNIFORME (botões CALL/PUT: centenas de px
     *   de largura com densidade quase constante) — candles largos
     *   encostados têm densidade variando de um para outro, e candle
     *   sozinho tem dezenas de px, não centenas;
     * - coluna colorida atravessando quase a altura toda (barra de %).
     * Candle grande de queda/subida forte, mesmo sólido e ocupando
     * metade da altura na parte inferior/superior, NÃO é mascarado:
     * ele não atravessa a tela toda nem forma platô uniforme largo.
     */
    fun uiMask(totalCol: IntArray, width: Int, height: Int,
               colTop: IntArray? = null, colBottom: IntArray? = null): BooleanArray {
        val masked = BooleanArray(width)
        if (colTop != null && colBottom != null) {
            for (x in 0 until width) {
                val span = if (colBottom[x] >= 0) colBottom[x] - colTop[x] + 1 else 0
                if (totalCol[x] > height * 0.50 && span > height * 0.72) masked[x] = true
            }
        }
        val plateauDensity = height * 0.16
        val plateauMinWidth = max(64, (width * 0.035).toInt())
        var runStart = -1
        for (x in 0..width) {
            val dense = x < width && totalCol[x] >= plateauDensity
            if (dense && runStart < 0) runStart = x
            if (!dense && runStart >= 0) {
                if (x - runStart > plateauMinWidth) {
                    // Núcleo do platô: apara bordas arredondadas/texto e
                    // exige densidade uniforme, como botão sólido.
                    val densities = (runStart until x).map { totalCol[it] }.sorted()
                    val median = densities[densities.size / 2]
                    var coreL = runStart; var coreR = x
                    while (coreL < coreR && totalCol[coreL] < median * 0.80) coreL++
                    while (coreR > coreL && totalCol[coreR - 1] < median * 0.80) coreR--
                    val coreMin = (coreL until coreR).minOfOrNull { totalCol[it] } ?: 0
                    val coreMax = (coreL until coreR).maxOfOrNull { totalCol[it] } ?: 0
                    if (coreR - coreL > plateauMinWidth && coreMax > 0 &&
                        coreMin >= coreMax * 0.78) {
                        for (i in runStart until x) masked[i] = true
                    }
                }
                runStart = -1
            }
        }
        // Dilata 4px: borda/antialiasing do bloco de UI não vira candle.
        val dilated = masked.copyOf()
        for (x in 0 until width) if (masked[x]) {
            for (d in -4..4) if (x + d in 0 until width) dilated[x + d] = true
        }
        return dilated
    }

    /** Faixas horizontais candidatas: colunas coloridas não mascaradas. */
    private fun candidateBands(totalCol: IntArray, masked: BooleanArray,
                               width: Int, height: Int): List<Pair<Int, Int>> {
        // Vão tolerado entre candles: timeframe curto espaça os candles
        // (vãos de dezenas de px); 24px fragmentava a faixa do gráfico.
        val gapTol = (width / 20).coerceIn(48, 140)
        val bands = mutableListOf<Pair<Int, Int>>()
        var curL = -1; var gap = 0; var last = -1
        fun close() {
            if (curL >= 0 && last - curL >= 24) bands += curL to (last + 1)
            curL = -1; gap = 0
        }
        for (x in 0 until width) {
            if (!masked[x] && totalCol[x] >= MIN_COLUMN_PIXELS) {
                if (curL < 0) curL = x
                last = x; gap = 0
            } else if (curL >= 0) {
                gap++
                if (gap > gapTol) close()
            }
        }
        close()
        // Pontuação: colunas com cara de candle (densidade moderada).
        fun score(band: Pair<Int, Int>): Int {
            var s = 0
            for (x in band.first until band.second) {
                if (!masked[x] && totalCol[x] >= MIN_COLUMN_PIXELS) s++
            }
            return s
        }
        return bands.sortedByDescending { score(it) }
    }

    /**
     * Calibragem automática completa: funde as faixas visíveis com cara
     * de gráfico (a janela flutuante pode partir o gráfico em duas; as
     * duas metades visíveis contam), depois acha a faixa vertical dos
     * candles dentro dela, cortando abas/botões de topo e base.
     */
    private fun calibrate(cls: ByteArray, totalCol: IntArray, masked: BooleanArray,
                          width: Int, height: Int,
                          exclude: List<RectPx>): Pair<RectPx, BooleanArray>? {
        val bands = candidateBands(totalCol, masked, width, height)
        if (bands.isEmpty()) return null
        fun score(band: Pair<Int, Int>): Int {
            var s = 0
            for (x in band.first until band.second) {
                if (!masked[x] && totalCol[x] >= MIN_COLUMN_PIXELS) s++
            }
            return s
        }
        val best = score(bands.first())
        if (best < 6) return null
        val chosen = bands.filter { score(it) >= max(12, (best * 0.25).toInt()) }
        val left = chosen.minOf { it.first }
        val right = chosen.maxOf { it.second }
        if (right - left < 40) return null

        // Linhas dentro da faixa escolhida, fora de máscara/exclusão.
        val rowCount = IntArray(height)
        for (y in 0 until height) {
            var c = 0
            val rowOff = y * width
            for (x in left until right) {
                if (masked[x]) continue
                if (cls[rowOff + x].toInt() != 0) c++
            }
            rowCount[y] = c
        }
        // Linha de UI: colorida em quase toda a largura da faixa.
        val spanW = right - left
        val minRow = max(8, (spanW * 0.02).toInt())
        val eff = IntArray(height) {
            if (rowCount[it] > spanW * 0.75 || rowCount[it] < minRow) 0 else rowCount[it]
        }
        // Faixa vertical com mais pixels coloridos, tolerando vãos.
        val gapTol = max(70, height / 7)
        var bestTop = -1; var bestBottom = -1; var bestScore = -1L
        var curTop = -1; var curLast = -1; var curScore = 0L; var gap = 0
        fun closeBand() {
            if (curTop >= 0 && curScore > bestScore) {
                bestScore = curScore; bestTop = curTop; bestBottom = curLast
            }
            curTop = -1; curScore = 0; gap = 0
        }
        for (y in 0 until height) {
            if (eff[y] > 0) {
                if (curTop < 0) curTop = y
                curLast = y; curScore += eff[y]; gap = 0
            } else if (curTop >= 0) {
                gap++
                if (gap > gapTol) closeBand()
            }
        }
        closeBand()
        if (bestTop < 0 || bestBottom - bestTop < 30) return null
        // Folga vertical: o candle mais alto não pode ocupar a região
        // inteira, senão ele mesmo seria rejeitado como barra de UI.
        val pad = max(24, (bestBottom - bestTop) / 10)
        val top = max(0, bestTop - pad)
        val bottom = min(height, bestBottom + 1 + pad)
        // Linhas de UI (barra do topo/base) mascaradas: a folga da região
        // pode invadir a barra, mas os pixels dela não entram na leitura
        // (senão a densidade da barra funde todos os candles num grupo).
        val rowMasked = BooleanArray(height) { rowCount[it] > spanW * 0.75 }
        var t = top; var b = bottom
        while (t < bestTop && rowMasked[t]) t++
        while (b > bestBottom + 1 && rowMasked[b - 1]) b--
        return RectPx(left, t, right, b) to rowMasked
    }

    /**
     * Calibragem automática (compatibilidade): maior faixa horizontal
     * com cara de gráfico, já sem os blocos sólidos de UI.
     */
    fun calibrateRegion(totalCol: IntArray, greenRow: IntArray, redRow: IntArray,
                        width: Int, height: Int): RectPx? {
        val masked = uiMask(totalCol, width, height)
        val bands = candidateBands(totalCol, masked, width, height)
        if (bands.isEmpty()) return null
        val (left, right) = bands.first()
        val uiRow = BooleanArray(height) { (greenRow[it] + redRow[it]) > width * 0.55 }
        var top = 0
        while (top < height && (uiRow[top] || greenRow[top] + redRow[top] == 0)) top++
        var bottom = height - 1
        while (bottom > top && (uiRow[bottom] || greenRow[bottom] + redRow[bottom] == 0)) bottom--
        if (bottom - top < 40 || right - left < 40) return null
        return RectPx(left, top, right, bottom + 1)
    }

    /**
     * Separa grupos de colunas: primeiro segmentos contíguos de colunas
     * coloridas (vão de fundo entre candles separa), depois corte nos
     * VALES só dentro de segmento largo demais (candles fundidos).
     * Cortar por vale em tudo fazia o doji curto sumir entre candles
     * altos: o corpo dele tem densidade menor que o limite do vale.
     */
    fun splitByValleys(density: IntArray, region: RectPx, relaxed: Boolean = false): List<Pair<Int, Int>> {
        val segments = mutableListOf<Pair<Int, Int>>()
        var start = -1
        var prev = -1
        for (x in region.left until region.right) {
            if (density[x] >= MIN_COLUMN_PIXELS) {
                if (start < 0) start = x
                prev = x
            } else if (start >= 0) {
                segments += start to (prev + 1)
                start = -1
            }
        }
        if (start >= 0) segments += start to (prev + 1)
        val usable = segments.filter { it.second - it.first >= 2 }
        if (usable.isEmpty()) return emptyList()

        val cols = (region.left until region.right).filter { density[it] >= MIN_COLUMN_PIXELS }
        val sorted = cols.map { density[it] }.sorted()
        val median = sorted[sorted.size / 2].coerceAtLeast(1)
        val factor = if (relaxed) 0.12 else 0.22
        val valleyLimit = min(max(MIN_COLUMN_PIXELS, (median * factor).toInt()),
            if (relaxed) 14 else 28)
        val widths = usable.map { it.second - it.first }.sorted()
        val medianW = widths[widths.size / 2]
        val wideLimit = max(72, (medianW * 2.5).toInt())

        val groups = mutableListOf<Pair<Int, Int>>()
        for ((l, r) in usable) {
            if (r - l <= wideLimit) { groups += l to r; continue }
            // Segmento largo: corta nos vales (colunas de pavio/fundo
            // entre corpos), mantendo peças de pelo menos 2px.
            var pieceStart = l
            var x = l
            while (x < r) {
                if (density[x] <= valleyLimit) {
                    var valleyEnd = x
                    while (valleyEnd < r && density[valleyEnd] <= valleyLimit) valleyEnd++
                    if (x - pieceStart >= 2 && valleyEnd < r) {
                        groups += pieceStart to x
                        pieceStart = valleyEnd
                    }
                    x = valleyEnd
                } else x++
            }
            if (r - pieceStart >= 2) groups += pieceStart to r
            else if (groups.isEmpty() || groups.last().second != r) groups += l to r
        }
        return groups.filter { it.second - it.first >= 2 }
    }

    /** Subdivide grupo largo no vale mais fundo do terço central. */
    fun splitWide(density: IntArray, l: Int, r: Int, maxWidth: Int): List<Pair<Int, Int>> {
        if (r - l <= maxWidth) return listOf(l to r)
        val from = l + (r - l) / 3
        val to = r - (r - l) / 3
        var cut = from
        for (x in from until to) if (density[x] < density[cut]) cut = x
        if (cut <= l || cut >= r - 1) return listOf(l to r)
        return splitWide(density, l, cut, maxWidth) + splitWide(density, cut + 1, r, maxWidth)
    }

    private fun buildCandle(cls: ByteArray, width: Int, region: RectPx,
                            gl: Int, gr: Int, masked: BooleanArray,
                            rowMasked: BooleanArray,
                            exclude: List<RectPx>, relaxed: Boolean): Candle? {
        val gw = gr - gl
        // Grupo com centro atrás da JANELA flutuante é resto de borda/
        // texto da própria janela ou candle coberto: não conta. Só
        // retângulo ALTO (janela) rejeita: a faixa fina da linha roxa
        // cobre a largura toda do gráfico, e rejeitar por ela zerava
        // TODOS os candles enquanto a linha estava na tela — a leitura
        // caía pra neutro/aguardando e o ciclo parava (bug 1.22/1.23).
        // A faixa fina já é ignorada pixel a pixel na classificação.
        if (exclude.any { it.height > 48 && (gl + gr) / 2 in it.left until it.right }) return null
        // Candle largo de timeframe curto / região visível estreita (janela
        // cobrindo metade): o teto antigo (largura da região/4) rejeitava.
        if (gw < 2 || gw > max(120, region.width / 2)) return null
        var green = 0; var red = 0
        var wickTop = Int.MAX_VALUE; var wickBottom = -1
        val rowFill = IntArray(region.height)
        for (x in gl until gr) {
            if (masked[x]) continue
            for (y in region.top until region.bottom) {
                if (rowMasked[y]) continue
                val k = cls[y * width + x].toInt()
                val g = k == 1; val r = k == 2
                if (g || r) {
                    if (g) green++ else red++
                    rowFill[y - region.top]++
                    if (y < wickTop) wickTop = y
                    if (y > wickBottom) wickBottom = y
                }
            }
        }
        val total = green + red
        // Doji largo e curto tem poucos pixels por coluna de largura.
        val minTotal = if (relaxed) gw * 1.2 else gw * 2.0
        if (total < max(10.0, minTotal)) return null
        val h = wickBottom - wickTop + 1
        if (h < if (relaxed) 3 else 4) return null
        // Bloco sólido ocupando a região toda = UI, não candle. Candle
        // alto legítimo tem pavio fino: preenchimento bem abaixo de 100%.
        val fill = total.toDouble() / (gw.toDouble() * h)
        if (h >= region.height * 0.97) return null
        // Candle grande e sólido de queda/subida forte também tem
        // preenchimento ~100%: só rejeita sólido se for largo demais
        // para ser candle (pedaço de botão que escapou da máscara).
        if (fill > 0.92 && h > region.height * 0.60 && gw > 110) return null
        // Corpo: linhas preenchidas em boa parte da largura do grupo.
        var bodyTop = -1; var bodyBottom = -1
        val bodyFillMin = max(2, (gw * if (relaxed) 0.30 else 0.40).toInt())
        for (i in rowFill.indices) {
            if (rowFill[i] >= bodyFillMin) {
                if (bodyTop < 0) bodyTop = region.top + i
                bodyBottom = region.top + i
            }
        }
        if (bodyTop < 0) { bodyTop = wickTop; bodyBottom = wickBottom }
        val dir = when {
            green > red * 1.25 -> CandleDirection.ALTA
            red > green * 1.25 -> CandleDirection.BAIXA
            else -> CandleDirection.NEUTRO
        }
        fun norm(y: Int) = (region.bottom - 1 - y).toDouble() / max(1, region.height - 1)
        // Candle neutro/doji não deve ser forçado artificialmente para baixa.
        // Mantém abertura e fechamento no centro do corpo quando as cores
        // não permitem determinar uma direção confiável.
        val bodyMid = (bodyTop + bodyBottom) / 2
        val openY = when (dir) {
            CandleDirection.ALTA -> bodyBottom
            CandleDirection.BAIXA -> bodyTop
            CandleDirection.NEUTRO -> bodyMid
        }
        val closeY = when (dir) {
            CandleDirection.ALTA -> bodyTop
            CandleDirection.BAIXA -> bodyBottom
            CandleDirection.NEUTRO -> bodyMid
        }
        return Candle(
            centerX = (gl + gr) / 2, widthPx = gw, direction = dir,
            open = norm(openY), high = norm(wickTop), low = norm(wickBottom),
            close = norm(closeY),
            bodyTopPx = bodyTop, bodyBottomPx = bodyBottom,
            wickTopPx = wickTop, wickBottomPx = wickBottom
        )
    }
}

package com.iutraderai.analysis

import kotlin.math.max
import kotlin.math.min

/**
 * Detecção de candles a partir dos pixels capturados.
 *
 * Correções em relação ao comportamento relatado (951 colunas coloridas
 * virando só 3 candles):
 * 1. A região analisada é calibrada automaticamente para a área densa de
 *    candles, e qualquer retângulo excluído (a própria janela flutuante)
 *    é ignorado pixel a pixel — a janela nunca entra na análise.
 * 2. Candles adjacentes são separados por VALES de densidade: entre dois
 *    corpos há colunas de pavio/fundo com contagem muito menor. Agrupar
 *    apenas colunas contíguas com algum pixel colorido funde a fileira
 *    inteira em poucos grupos gigantes; aqui o corte é feito nos vales.
 * 3. Colunas de UI (botões grandes verdes/vermelhos da plataforma) são
 *    rejeitadas por altura/largura incompatíveis com candle.
 */
object CandleDetector {

    private const val COLOR_MARGIN = 28
    private const val MIN_COLUMN_PIXELS = 3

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
    fun detect(pixels: IntArray, width: Int, height: Int, exclude: List<RectPx> = emptyList()): DetectionResult {
        require(width > 0 && height > 0) { "dimensões inválidas: ${width}x$height" }
        require(pixels.size >= width * height) { "buffer menor que width*height" }

        // Contagem por coluna de pixels verdes/vermelhos (fora das exclusões).
        val greenCol = IntArray(width)
        val redCol = IntArray(width)
        val greenRow = IntArray(height)
        val redRow = IntArray(height)
        var analyzed = 0L
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                if (exclude.any { it.contains(x, y) }) continue
                analyzed++
                val p = pixels[rowOff + x]
                if (isGreen(p)) { greenCol[x]++; greenRow[y]++ }
                else if (isRed(p)) { redCol[x]++; redRow[y]++ }
            }
        }
        val totalCol = IntArray(width) { greenCol[it] + redCol[it] }
        val coloredColumns = totalCol.count { it >= MIN_COLUMN_PIXELS }
        if (coloredColumns < 6) {
            return DetectionResult(emptyList(), null, coloredColumns, analyzed, 0,
                listOf("colunas coloridas insuficientes: $coloredColumns"))
        }

        val region = calibrateRegion(totalCol, greenRow, redRow, width, height)
            ?: return DetectionResult(emptyList(), null, coloredColumns, analyzed, 0,
                listOf("calibragem automática não encontrou região de gráfico"))

        // Densidade por coluna restrita à região calibrada.
        val density = IntArray(width)
        for (x in region.left until region.right) {
            var c = 0
            for (y in region.top until region.bottom) {
                if (exclude.any { it.contains(x, y) }) continue
                val p = pixels[y * width + x]
                if (isGreen(p) || isRed(p)) c++
            }
            density[x] = c
        }

        // Colunas de UI (barra vertical verde/vermelha da plataforma,
        // quase a altura toda) nao sao candle e fundem grupos vizinhos.
        for (x in region.left until region.right) {
            if (density[x] > region.height * 0.92) density[x] = 0
        }
        // Grupo largo demais (janela cobrindo parte do grafico, texto da
        // propria janela vazando) e subdividido nos vales mais fundos em
        // vez de rejeitado inteiro -> leitura nao zera por um grupo so.
        val groups = splitByValleys(density, region)
            .flatMap { (l, r) -> splitWide(density, l, r, max(24, region.width / 4)) }
        val candles = mutableListOf<Candle>()
        var rejected = 0
        val reasons = mutableListOf<String>()
        for ((gl, gr) in groups) {
            val candle = buildCandle(pixels, width, region, gl, gr, exclude)
            if (candle == null) {
                rejected++
                reasons += "grupo x=$gl..$gr rejeitado (largura/altura/cor incompatível)"
            } else candles += candle
        }
        return DetectionResult(candles.sortedBy { it.centerX }, region, coloredColumns,
            analyzed, rejected, reasons)
    }

    /**
     * Calibragem automática: maior faixa horizontal contínua com colunas
     * coloridas densas, cortando faixas de UI no topo/base (linhas cuja
     * largura colorida é quase a tela inteira = barra/botão, não candle).
     */
    fun calibrateRegion(totalCol: IntArray, greenRow: IntArray, redRow: IntArray,
                        width: Int, height: Int): RectPx? {
        // Linhas de UI: >55% da largura colorida numa única linha.
        val uiRow = BooleanArray(height) { (greenRow[it] + redRow[it]) > width * 0.55 }
        var top = 0
        while (top < height && (uiRow[top] || greenRow[top] + redRow[top] == 0)) top++
        var bottom = height - 1
        while (bottom > top && (uiRow[bottom] || greenRow[bottom] + redRow[bottom] == 0)) bottom--
        if (bottom - top < 40) return null

        // Faixa horizontal: colunas com densidade mínima, tolerando vãos
        // pequenos entre candles (até 24 px), escolhendo a maior faixa.
        var bestL = -1; var bestR = -1; var curL = -1; var gap = 0; var last = -1
        for (x in 0 until width) {
            if (totalCol[x] >= MIN_COLUMN_PIXELS) {
                if (curL < 0) curL = x
                last = x; gap = 0
            } else if (curL >= 0) {
                gap++
                if (gap > 24) {
                    if (last - curL > bestR - bestL) { bestL = curL; bestR = last }
                    curL = -1; gap = 0
                }
            }
        }
        if (curL >= 0 && last - curL > bestR - bestL) { bestL = curL; bestR = last }
        if (bestL < 0 || bestR - bestL < 40) return null
        return RectPx(bestL, top, bestR + 1, bottom + 1)
    }

    /**
     * Separa grupos de colunas cortando nos vales: uma coluna é "vale" se
     * sua densidade é < 35% da mediana das colunas densas vizinhas ou zero.
     * É isto que impede candles vizinhos de fundirem num grupo só.
     */
    fun splitByValleys(density: IntArray, region: RectPx): List<Pair<Int, Int>> {
        val cols = (region.left until region.right).filter { density[it] >= MIN_COLUMN_PIXELS }
        if (cols.isEmpty()) return emptyList()
        val sorted = cols.map { density[it] }.sorted()
        val median = sorted[sorted.size / 2].coerceAtLeast(1)
        val valleyLimit = max(MIN_COLUMN_PIXELS, (median * 0.35).toInt())

        val groups = mutableListOf<Pair<Int, Int>>()
        var start = -1
        var prev = -1
        for (x in region.left until region.right) {
            val dense = density[x] > valleyLimit
            if (dense) {
                if (start < 0) start = x
                prev = x
            } else if (start >= 0) {
                // Fecha só se o vale tiver pelo menos 1 coluna ou for fim de faixa densa.
                groups += start to (prev + 1)
                start = -1
            }
        }
        if (start >= 0) groups += start to (prev + 1)
        // Remove grupos de 1px (ruído/pavio solto) fundindo no vizinho mais próximo quando colado.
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

    private fun buildCandle(pixels: IntArray, width: Int, region: RectPx,
                            gl: Int, gr: Int, exclude: List<RectPx>): Candle? {
        val gw = gr - gl
        if (gw < 2 || gw > region.width / 4) return null
        var green = 0; var red = 0
        var wickTop = Int.MAX_VALUE; var wickBottom = -1
        val rowFill = IntArray(region.height)
        for (x in gl until gr) {
            for (y in region.top until region.bottom) {
                if (exclude.any { it.contains(x, y) }) continue
                val p = pixels[y * width + x]
                val g = isGreen(p); val r = if (!g) isRed(p) else false
                if (g || r) {
                    if (g) green++ else red++
                    rowFill[y - region.top]++
                    if (y < wickTop) wickTop = y
                    if (y > wickBottom) wickBottom = y
                }
            }
        }
        val total = green + red
        if (total < gw * 4) return null
        val h = wickBottom - wickTop + 1
        if (h < 6 || h > region.height * 0.92) return null // barra de UI / ruído
        // Corpo: linhas preenchidas em >=55% da largura do grupo.
        var bodyTop = -1; var bodyBottom = -1
        for (i in rowFill.indices) {
            if (rowFill[i] >= max(2, (gw * 0.55).toInt())) {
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
        val openY = if (dir == CandleDirection.ALTA) bodyBottom else bodyTop
        val closeY = if (dir == CandleDirection.ALTA) bodyTop else bodyBottom
        return Candle(
            centerX = (gl + gr) / 2, widthPx = gw, direction = dir,
            open = norm(openY), high = norm(wickTop), low = norm(wickBottom),
            close = norm(closeY),
            bodyTopPx = bodyTop, bodyBottomPx = bodyBottom,
            wickTopPx = wickTop, wickBottomPx = wickBottom
        )
    }
}

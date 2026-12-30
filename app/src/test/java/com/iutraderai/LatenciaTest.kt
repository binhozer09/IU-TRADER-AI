package com.iutraderai

import com.iutraderai.analysis.FrameBuffer
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

/** Latência do espelho: reuso de buffers e miniatura em uma passada,
 *  sem trocar as cores (verde = alta, vermelho = baixa). */
class LatenciaTest {

    @Test fun reusoDeBuffersMantemCores() {
        val w = 4; val h = 2; val rowStride = w * 4 + 8
        val buf = ByteBuffer.allocate(rowStride * h)
        // Linha 0: verde puro; linha 1: vermelho puro (RGBA).
        for (x in 0 until w) {
            buf.put(x * 4, 0); buf.put(x * 4 + 1, 200.toByte()); buf.put(x * 4 + 2, 64); buf.put(x * 4 + 3, 255.toByte())
            val o = rowStride + x * 4
            buf.put(o, 224.toByte()); buf.put(o + 1, 32); buf.put(o + 2, 32); buf.put(o + 3, 255.toByte())
        }
        val reuse = IntArray(w * h); val row = ByteArray(rowStride)
        val frame = FrameBuffer.toArgb(buf, w, h, 4, rowStride, {}, reuse, row)!!
        assertSame("deve reutilizar o mesmo IntArray", reuse, frame.pixels)
        assertEquals(200, (frame.pixels[0] shr 8) and 0xFF)   // verde
        assertEquals(224, (frame.pixels[w] shr 16) and 0xFF)  // vermelho
    }

    @Test fun miniaturaDiretoDoBufferMantemCores() {
        val w = 880; val h = 440; val rowStride = w * 4 + 16
        val buf = ByteBuffer.allocate(rowStride * h)
        for (y in 0 until h) for (x in 0 until w) {
            val o = y * rowStride + x * 4
            if (x < w / 2) { buf.put(o, 0); buf.put(o + 1, 200.toByte()); buf.put(o + 2, 64) }
            else { buf.put(o, 224.toByte()); buf.put(o + 1, 32); buf.put(o + 2, 32) }
            buf.put(o + 3, 255.toByte())
        }
        val (thumb, th) = FrameBuffer.thumbnailFromRgba(buf, w, h, 4, rowStride, 440)
        assertEquals(220, th)
        assertEquals(200, (thumb[0] shr 8) and 0xFF)    // verde
        assertEquals(224, (thumb[439] shr 16) and 0xFF) // vermelho
    }

    @Test fun miniaturaDoEspelhoMantemVerdeEVermelho() {
        val w = 880; val h = 440
        val green = (0xFF shl 24) or (0x00 shl 16) or (0xC8 shl 8) or 0x40
        val red = (0xFF shl 24) or (0xE0 shl 16) or (0x20 shl 8) or 0x20
        val px = IntArray(w * h) { i -> if (i % w < w / 2) green else red }
        val (thumb, th) = FrameBuffer.downsample(px, w, h, 440)
        assertEquals(220, th)
        assertEquals(green, thumb[0])
        assertEquals(red, thumb[439])
    }
}

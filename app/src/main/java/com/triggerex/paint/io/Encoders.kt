package com.triggerex.paint.io

import android.graphics.Bitmap
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Android can read BMP and GIF but not write them, so these two are encoded here. Both ignore alpha. */
object BmpEncoder {
    fun encode(bitmap: Bitmap, out: OutputStream) {
        val w = bitmap.width
        val h = bitmap.height
        val stride = (w * 3 + 3) / 4 * 4
        val header = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN)
        header.put('B'.code.toByte()).put('M'.code.toByte())
        header.putInt(54 + stride * h).putInt(0).putInt(54)
        header.putInt(40).putInt(w).putInt(h).putShort(1).putShort(24)
        header.putInt(0).putInt(stride * h).putInt(3780).putInt(3780).putInt(0).putInt(0)
        out.write(header.array())
        val px = IntArray(w)
        val row = ByteArray(stride)
        for (y in h - 1 downTo 0) {
            bitmap.getPixels(px, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                row[x * 3] = px[x].toByte()
                row[x * 3 + 1] = (px[x] shr 8).toByte()
                row[x * 3 + 2] = (px[x] shr 16).toByte()
            }
            out.write(row)
        }
    }
}

object GifEncoder {
    fun encode(bitmap: Bitmap, out: OutputStream) {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        val indexed = ByteArray(w * h)

        val exact = HashMap<Int, Int>()
        val histogram = IntArray(1 shl 15)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (c in row) {
                if (exact.size <= 256) exact.getOrPut(c and 0xFFFFFF) { exact.size }
                histogram[key(c)]++
            }
        }
        val palette = IntArray(256)
        val lookup: (Int) -> Int
        if (exact.size <= 256) {
            for ((c, i) in exact) palette[i] = c
            lookup = { exact.getValue(it and 0xFFFFFF) }
        } else {
            val map = medianCut(histogram, palette)
            lookup = { map[key(it)] }
        }
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) indexed[y * w + x] = lookup(row[x]).toByte()
        }

        out.write("GIF89a".toByteArray())
        short(out, w); short(out, h)
        out.write(0xF7); out.write(0); out.write(0) // global table of 256 colours
        for (c in palette) { out.write(c shr 16 and 255); out.write(c shr 8 and 255); out.write(c and 255) }
        out.write(0x2C); short(out, 0); short(out, 0); short(out, w); short(out, h); out.write(0)
        lzw(indexed, out)
        out.write(0x3B)
    }

    private fun key(c: Int) = (c shr 9 and 0x7C00) or (c shr 6 and 0x3E0) or (c shr 3 and 0x1F)
    private fun short(out: OutputStream, v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }

    private fun medianCut(hist: IntArray, palette: IntArray): IntArray {
        class Bucket(val colors: List<Int>) {
            val count = colors.sumOf { hist[it].toLong() }
            val shift: Int
            val spread: Int
            init {
                val spreads = intArrayOf(10, 5, 0).map { s ->
                    s to colors.maxOf { it shr s and 31 } - colors.minOf { it shr s and 31 }
                }
                val best = spreads.maxBy { it.second }
                shift = best.first
                spread = best.second
            }
        }
        val buckets = mutableListOf(Bucket(hist.indices.filter { hist[it] > 0 }))
        while (buckets.size < 256) {
            val b = buckets.filter { it.spread > 0 }.maxByOrNull { it.count * it.spread } ?: break
            val sorted = b.colors.sortedBy { it shr b.shift and 31 }
            var seen = 0L
            var cut = 0
            while (cut < sorted.size - 1 && seen < b.count / 2) seen += hist[sorted[cut++]]
            cut = cut.coerceIn(1, sorted.size - 1)
            buckets.remove(b)
            buckets += Bucket(sorted.subList(0, cut))
            buckets += Bucket(sorted.subList(cut, sorted.size))
        }
        val map = IntArray(1 shl 15)
        buckets.forEachIndexed { i, b ->
            fun avg(s: Int): Int {
                val v = b.colors.sumOf { (it shr s and 31).toLong() * hist[it] }
                return (v * 255 / (31 * b.count)).toInt()
            }
            palette[i] = (avg(10) shl 16) or (avg(5) shl 8) or avg(0)
            for (c in b.colors) map[c] = i
        }
        return map
    }

    private fun lzw(data: ByteArray, out: OutputStream) {
        val clear = 256
        val end = 257
        out.write(8)
        val block = ByteArray(255)
        var blockLen = 0
        var acc = 0
        var bits = 0
        fun byte(b: Int) {
            block[blockLen++] = b.toByte()
            if (blockLen == 255) { out.write(255); out.write(block); blockLen = 0 }
        }
        var size = 9
        fun code(c: Int) {
            acc = acc or (c shl bits)
            bits += size
            while (bits >= 8) { byte(acc and 255); acc = acc ushr 8; bits -= 8 }
        }
        // table[prefix * 256 + byte] = code, valid only when stamped with the current generation.
        val table = ShortArray(4096 * 256)
        val stamp = ShortArray(4096 * 256)
        var generation = 1
        var next = 258
        code(clear)
        var prefix = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 255
            val slot = prefix * 256 + k
            if (stamp[slot] == generation.toShort()) { prefix = table[slot].toInt(); continue }
            code(prefix)
            if (next < 4096) {
                table[slot] = next.toShort()
                stamp[slot] = generation.toShort()
                if (next == 1 shl size && size < 12) size++
                next++
            } else {
                code(clear)
                size = 9
                next = 258
                if (++generation == 65536) { stamp.fill(0); generation = 1 }
            }
            prefix = k
        }
        code(prefix)
        code(end)
        if (bits > 0) byte(acc and 255)
        if (blockLen > 0) { out.write(blockLen); out.write(block, 0, blockLen) }
        out.write(0)
    }
}

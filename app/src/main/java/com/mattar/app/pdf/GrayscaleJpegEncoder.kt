package com.mattar.app.pdf

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Self-contained ITU-T T.81 / JFIF compliant 1-channel 8-bit baseline grayscale JPEG (SOF0) encoder.
 *
 * Uses a lightweight MCU-row sample (~6% of rows) to build image-adapted canonical Huffman tables
 * (ITU-T T.81 Annex K.2) followed by a single-pass streaming encode with 64-row strip-batched pixel
 * reads and zero intermediate token buffer allocations, producing compact single-component
 * luminance DCT bitstreams for PDFs with `/ColorSpace /DeviceGray`, `/BitsPerComponent 8`, and
 * `/Filter /DCTDecode`.
 */
internal object GrayscaleJpegEncoder {
    private const val STRIP_ROWS = 64
    private const val SAMPLE_ROW_STRIDE = 128 // 1 MCU row every 16 MCU rows (~6.25% sample)
    private const val SAMPLE_WEIGHT = 16

    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10,
        17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34,
        27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36,
        29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46,
        53, 60, 61, 54, 47, 55, 62, 63,
    )

    // Standard ITU-T T.81 Annex K Table K.1 luminance quantization table (natural 8x8 order)
    private val BASE_LUMA_QUANT = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61,
        12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56,
        14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77,
        24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101,
        72, 92, 95, 98, 112, 100, 103, 99,
    )

    // AAN FDCT scale factors: cos(k * pi / 16) * sqrt(2) for k > 0, 1.0 for k == 0
    private val AAN_SCALE = floatArrayOf(
        1.0f,
        1.3870399f,
        1.3065630f,
        1.1758755f,
        1.0f,
        0.7856950f,
        0.5411961f,
        0.2758994f,
    )

    fun encode(bitmap: Bitmap, quality: Int = 85): ByteArray {
        require(!bitmap.isRecycled) { "Cannot encode a recycled bitmap" }
        val width = bitmap.width
        val height = bitmap.height
        require(width in 1..65535 && height in 1..65535) {
            "Unsupported JPEG dimensions: ${width}x$height"
        }

        val q = quality.coerceIn(1, 100)
        val scale = if (q < 50) 5000 / q else 200 - q * 2
        val quantNatural = IntArray(64)
        val invQuant = FloatArray(64)
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val idx = row * 8 + col
                val qVal = ((BASE_LUMA_QUANT[idx] * scale + 50) / 100).coerceIn(1, 255)
                quantNatural[idx] = qVal
                invQuant[idx] = 1.0f / (8.0f * AAN_SCALE[row] * AAN_SCALE[col] * qVal.toFloat())
            }
        }

        val stripRows = min(STRIP_ROWS, height)
        val stripPixels = IntArray(width * stripRows)
        val block = FloatArray(64)
        val quantized = IntArray(64)

        // Sample 1 MCU row every 16 MCU rows to build image-adapted Huffman tables without
        // buffering tokens in memory. Seed all valid baseline symbols with frequency 1 so any
        // symbol appearing in unsampled rows always has a valid <= 16-bit canonical code.
        val dcFreq = IntArray(12) { 1 }
        val acFreq = IntArray(256)
        acFreq[0x00] = 1
        acFreq[0xF0] = 1
        for (run in 0..15) {
            for (cat in 1..10) {
                acFreq[(run shl 4) or cat] = 1
            }
        }

        var sampleY = 0
        while (sampleY < height) {
            val mcuRowsAvailable = min(8, height - sampleY)
            bitmap.getPixels(stripPixels, 0, width, 0, sampleY, width, mcuRowsAvailable)
            var samplePrevDc = 0
            var x = 0
            while (x < width) {
                fillAndQuantizeBlock(
                    stripPixels = stripPixels,
                    width = width,
                    localY = 0,
                    mcuRowsAvailable = mcuRowsAvailable,
                    x = x,
                    invQuant = invQuant,
                    block = block,
                    quantized = quantized,
                )
                val dc = quantized[0]
                val diff = dc - samplePrevDc
                samplePrevDc = dc
                dcFreq[if (diff == 0) 0 else bitCategory(diff)] += SAMPLE_WEIGHT

                var lastNonZero = 63
                while (lastNonZero > 0 && quantized[lastNonZero] == 0) {
                    lastNonZero--
                }
                if (lastNonZero == 0) {
                    acFreq[0x00] += SAMPLE_WEIGHT
                } else {
                    var zeroRun = 0
                    for (i in 1..lastNonZero) {
                        val ac = quantized[i]
                        if (ac == 0) {
                            zeroRun++
                        } else {
                            while (zeroRun >= 16) {
                                acFreq[0xF0] += SAMPLE_WEIGHT
                                zeroRun -= 16
                            }
                            acFreq[(zeroRun shl 4) or bitCategory(ac)] += SAMPLE_WEIGHT
                            zeroRun = 0
                        }
                    }
                    if (lastNonZero < 63) {
                        acFreq[0x00] += SAMPLE_WEIGHT
                    }
                }
                x += 8
            }
            sampleY += SAMPLE_ROW_STRIDE
        }

        val dcTable = buildOptimalHuffman(dcFreq)
        val acTable = buildOptimalHuffman(acFreq)
        val dcCodes = dcTable.codes
        val dcSizes = dcTable.sizes
        val acCodes = acTable.codes
        val acSizes = acTable.sizes

        val out = ByteArrayOutputStream((width * height / 8).coerceAtLeast(4096))
        writeMarker(out, 0xD8) // SOI
        writeApp0(out) // APP0 JFIF 1.01
        writeDqt(out, quantNatural) // DQT (1 luminance table, id 0)
        writeSof0(out, width, height) // SOF0 (8-bit precision, 1 component = DeviceGray)
        writeDht(out, 0x00, dcTable.bits, dcTable.vals) // DHT DC table 0
        writeDht(out, 0x10, acTable.bits, acTable.vals) // DHT AC table 0
        writeSos(out) // SOS (1 component)

        // Single-pass streaming: read 64-row strips (8 MCU rows per JNI call), run FDCT +
        // quantization, and emit Huffman-coded bits directly with zero intermediate token buffer.
        val bitWriter = BitWriter(out)
        var prevDc = 0

        var stripY = 0
        while (stripY < height) {
            val rowsInStrip = min(stripRows, height - stripY)
            bitmap.getPixels(stripPixels, 0, width, 0, stripY, width, rowsInStrip)

            var localY = 0
            while (localY < rowsInStrip) {
                val mcuRowsAvailable = min(8, rowsInStrip - localY)
                var x = 0
                while (x < width) {
                    fillAndQuantizeBlock(
                        stripPixels = stripPixels,
                        width = width,
                        localY = localY,
                        mcuRowsAvailable = mcuRowsAvailable,
                        x = x,
                        invQuant = invQuant,
                        block = block,
                        quantized = quantized,
                    )

                    // Emit DC difference immediately
                    val dc = quantized[0]
                    val diff = dc - prevDc
                    prevDc = dc
                    if (diff == 0) {
                        bitWriter.writeBits(dcCodes[0], dcSizes[0])
                    } else {
                        val category = bitCategory(diff)
                        val encodedDiff = if (diff > 0) diff else diff + (1 shl category) - 1
                        bitWriter.writeBits(dcCodes[category], dcSizes[category])
                        bitWriter.writeBits(encodedDiff, category)
                    }

                    // Emit AC coefficients (indices 1..63) immediately
                    var lastNonZero = 63
                    while (lastNonZero > 0 && quantized[lastNonZero] == 0) {
                        lastNonZero--
                    }
                    if (lastNonZero == 0) {
                        bitWriter.writeBits(acCodes[0x00], acSizes[0x00])
                    } else {
                        var zeroRun = 0
                        for (i in 1..lastNonZero) {
                            val ac = quantized[i]
                            if (ac == 0) {
                                zeroRun++
                            } else {
                                while (zeroRun >= 16) {
                                    bitWriter.writeBits(acCodes[0xF0], acSizes[0xF0])
                                    zeroRun -= 16
                                }
                                val category = bitCategory(ac)
                                val symbol = (zeroRun shl 4) or category
                                val encodedAc = if (ac > 0) ac else ac + (1 shl category) - 1
                                bitWriter.writeBits(acCodes[symbol], acSizes[symbol])
                                bitWriter.writeBits(encodedAc, category)
                                zeroRun = 0
                            }
                        }
                        if (lastNonZero < 63) {
                            bitWriter.writeBits(acCodes[0x00], acSizes[0x00])
                        }
                    }

                    x += 8
                }
                localY += 8
            }
            stripY += rowsInStrip
        }

        bitWriter.flush()
        writeMarker(out, 0xD9) // EOI
        return out.toByteArray()
    }

    private fun fillAndQuantizeBlock(
        stripPixels: IntArray,
        width: Int,
        localY: Int,
        mcuRowsAvailable: Int,
        x: Int,
        invQuant: FloatArray,
        block: FloatArray,
        quantized: IntArray,
    ) {
        // Fill 8x8 luma block with edge replication for partial boundary MCUs
        for (by in 0 until 8) {
            val srcRow = (localY + min(by, mcuRowsAvailable - 1)) * width
            val dstRow = by * 8
            for (bx in 0 until 8) {
                val srcX = min(x + bx, width - 1)
                val px = stripPixels[srcRow + srcX]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 77 + g * 150 + b * 29) shr 8
                block[dstRow + bx] = (luma - 128).toFloat()
            }
        }

        fdctAan(block)

        for (i in 0 until 64) {
            val zzIdx = ZIGZAG[i]
            val coeff = (block[zzIdx] * invQuant[zzIdx]).roundToInt()
            quantized[i] = if (i == 0) {
                coeff.coerceIn(-1024, 1023)
            } else {
                coeff.coerceIn(-1023, 1023)
            }
        }
    }

    private class HuffmanTable(
        val bits: IntArray,
        val vals: IntArray,
        val codes: IntArray,
        val sizes: IntArray,
    )

    /**
     * Builds an optimal baseline JPEG Huffman table with maximum code length 16
     * following ITU-T T.81 Annex K.2 (Figures K.1, K.2, and K.3).
     */
    private fun buildOptimalHuffman(observedFreq: IntArray): HuffmanTable {
        val n = observedFreq.size
        val freq = IntArray(n + 1)
        System.arraycopy(observedFreq, 0, freq, 0, n)
        // Reserve dummy symbol n with frequency 1 so no real symbol gets an all-1s code
        freq[n] = 1

        val codeSize = IntArray(n + 1)
        val others = IntArray(n + 1) { -1 }

        while (true) {
            var v1 = -1
            var min1 = Int.MAX_VALUE
            for (i in 0..n) {
                val f = freq[i]
                if (f in 1..min1) {
                    min1 = f
                    v1 = i
                }
            }
            var v2 = -1
            var min2 = Int.MAX_VALUE
            for (i in 0..n) {
                val f = freq[i]
                if (i != v1 && f in 1..min2) {
                    min2 = f
                    v2 = i
                }
            }
            if (v2 < 0) break

            freq[v1] += freq[v2]
            freq[v2] = 0

            codeSize[v1]++
            while (others[v1] >= 0) {
                v1 = others[v1]
                codeSize[v1]++
            }
            others[v1] = v2
            codeSize[v2]++
            while (others[v2] >= 0) {
                v2 = others[v2]
                codeSize[v2]++
            }
        }

        val bitCounts = IntArray(33)
        for (i in 0..n) {
            val len = codeSize[i]
            if (len > 0) {
                bitCounts[len.coerceAtMost(32)]++
            }
        }

        // Limit code lengths to 16 bits (ITU-T T.81 Figure K.3)
        for (i in 32 downTo 17) {
            while (bitCounts[i] > 0) {
                var j = i - 2
                while (j > 0 && bitCounts[j] == 0) {
                    j--
                }
                bitCounts[i] -= 2
                bitCounts[i - 1] += 1
                bitCounts[j + 1] += 2
                bitCounts[j] -= 1
            }
        }

        // Remove the dummy symbol from the longest non-empty code length
        var maxLen = 16
        while (maxLen > 0 && bitCounts[maxLen] == 0) {
            maxLen--
        }
        if (maxLen > 0) {
            bitCounts[maxLen]--
        }

        val bits = IntArray(16) { bitCounts[it + 1] }
        val totalSymbols = bits.sum()
        val vals = IntArray(totalSymbols)
        var valIdx = 0
        for (len in 1..32) {
            for (symbol in 0 until n) {
                if (codeSize[symbol] == len) {
                    vals[valIdx++] = symbol
                }
            }
        }

        val codes = IntArray(n)
        val sizes = IntArray(n)
        var code = 0
        var idx = 0
        for (length in 1..16) {
            val count = bits[length - 1]
            for (k in 0 until count) {
                val symbol = vals[idx++]
                codes[symbol] = code
                sizes[symbol] = length
                code++
            }
            code = code shl 1
        }

        return HuffmanTable(bits = bits, vals = vals, codes = codes, sizes = sizes)
    }

    private fun fdctAan(data: FloatArray) {
        // Pass 1: process rows
        var offset = 0
        for (i in 0 until 8) {
            val d0 = data[offset]
            val d1 = data[offset + 1]
            val d2 = data[offset + 2]
            val d3 = data[offset + 3]
            val d4 = data[offset + 4]
            val d5 = data[offset + 5]
            val d6 = data[offset + 6]
            val d7 = data[offset + 7]

            val tmp0 = d0 + d7
            val tmp7 = d0 - d7
            val tmp1 = d1 + d6
            val tmp6 = d1 - d6
            val tmp2 = d2 + d5
            val tmp5 = d2 - d5
            val tmp3 = d3 + d4
            val tmp4 = d3 - d4

            val tmp10 = tmp0 + tmp3
            val tmp13 = tmp0 - tmp3
            val tmp11 = tmp1 + tmp2
            val tmp12 = tmp1 - tmp2

            data[offset] = tmp10 + tmp11
            data[offset + 4] = tmp10 - tmp11

            val z1 = (tmp12 + tmp13) * 0.70710677f
            data[offset + 2] = tmp13 + z1
            data[offset + 6] = tmp13 - z1

            val o10 = tmp4 + tmp5
            val o11 = tmp5 + tmp6
            val o12 = tmp6 + tmp7

            val z5 = (o10 - o12) * 0.38268343f
            val z2 = 0.5411961f * o10 + z5
            val z4 = 1.306563f * o12 + z5
            val z3 = o11 * 0.70710677f

            val z11 = tmp7 + z3
            val z13 = tmp7 - z3

            data[offset + 5] = z13 + z2
            data[offset + 3] = z13 - z2
            data[offset + 1] = z11 + z4
            data[offset + 7] = z11 - z4

            offset += 8
        }

        // Pass 2: process columns
        for (col in 0 until 8) {
            val d0 = data[col]
            val d1 = data[col + 8]
            val d2 = data[col + 16]
            val d3 = data[col + 24]
            val d4 = data[col + 32]
            val d5 = data[col + 40]
            val d6 = data[col + 48]
            val d7 = data[col + 56]

            val tmp0 = d0 + d7
            val tmp7 = d0 - d7
            val tmp1 = d1 + d6
            val tmp6 = d1 - d6
            val tmp2 = d2 + d5
            val tmp5 = d2 - d5
            val tmp3 = d3 + d4
            val tmp4 = d3 - d4

            val tmp10 = tmp0 + tmp3
            val tmp13 = tmp0 - tmp3
            val tmp11 = tmp1 + tmp2
            val tmp12 = tmp1 - tmp2

            data[col] = tmp10 + tmp11
            data[col + 32] = tmp10 - tmp11

            val z1 = (tmp12 + tmp13) * 0.70710677f
            data[col + 16] = tmp13 + z1
            data[col + 48] = tmp13 - z1

            val o10 = tmp4 + tmp5
            val o11 = tmp5 + tmp6
            val o12 = tmp6 + tmp7

            val z5 = (o10 - o12) * 0.38268343f
            val z2 = 0.5411961f * o10 + z5
            val z4 = 1.306563f * o12 + z5
            val z3 = o11 * 0.70710677f

            val z11 = tmp7 + z3
            val z13 = tmp7 - z3

            data[col + 40] = z13 + z2
            data[col + 24] = z13 - z2
            data[col + 8] = z11 + z4
            data[col + 56] = z11 - z4
        }
    }

    private fun bitCategory(value: Int): Int {
        var v = abs(value)
        var cat = 0
        while (v > 0) {
            v = v shr 1
            cat++
        }
        return cat
    }

    private fun writeMarker(out: ByteArrayOutputStream, marker: Int) {
        out.write(0xFF)
        out.write(marker)
    }

    private fun writeShort(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeApp0(out: ByteArrayOutputStream) {
        writeMarker(out, 0xE0)
        writeShort(out, 16)
        out.write('J'.code)
        out.write('F'.code)
        out.write('I'.code)
        out.write('F'.code)
        out.write(0x00)
        out.write(0x01) // JFIF 1.01
        out.write(0x01)
        out.write(0x00) // units = aspect ratio
        writeShort(out, 1) // Xdensity
        writeShort(out, 1) // Ydensity
        out.write(0x00) // Xthumbnail
        out.write(0x00) // Ythumbnail
    }

    private fun writeDqt(out: ByteArrayOutputStream, quantNatural: IntArray) {
        writeMarker(out, 0xDB)
        writeShort(out, 67)
        out.write(0x00) // Pq=0 (8-bit), Tq=0
        for (i in 0 until 64) {
            out.write(quantNatural[ZIGZAG[i]] and 0xFF)
        }
    }

    private fun writeSof0(out: ByteArrayOutputStream, width: Int, height: Int) {
        writeMarker(out, 0xC0)
        writeShort(out, 11) // 8 + 3 * 1
        out.write(8) // 8-bit sample precision
        writeShort(out, height)
        writeShort(out, width)
        out.write(1) // Nf = 1 component (DeviceGray)
        out.write(1) // Component ID = 1
        out.write(0x11) // H=1, V=1 sampling factors
        out.write(0) // Quantization table ID = 0
    }

    private fun writeDht(
        out: ByteArrayOutputStream,
        tableInfo: Int,
        bits: IntArray,
        vals: IntArray,
    ) {
        writeMarker(out, 0xC4)
        writeShort(out, 2 + 1 + 16 + vals.size)
        out.write(tableInfo)
        for (b in bits) {
            out.write(b and 0xFF)
        }
        for (v in vals) {
            out.write(v and 0xFF)
        }
    }

    private fun writeSos(out: ByteArrayOutputStream) {
        writeMarker(out, 0xDA)
        writeShort(out, 8) // 6 + 2 * 1
        out.write(1) // Ns = 1 component
        out.write(1) // Cs = component ID 1
        out.write(0x00) // Td = 0, Ta = 0
        out.write(0) // Ss = 0
        out.write(63) // Se = 63
        out.write(0) // Ah = 0, Al = 0
    }

    private class BitWriter(private val out: ByteArrayOutputStream) {
        private var bitBuffer = 0
        private var bitCount = 0

        fun writeBits(bits: Int, count: Int) {
            if (count <= 0) return
            val masked = bits and ((1 shl count) - 1)
            bitBuffer = (bitBuffer shl count) or masked
            bitCount += count
            while (bitCount >= 8) {
                bitCount -= 8
                val byteVal = (bitBuffer ushr bitCount) and 0xFF
                out.write(byteVal)
                if (byteVal == 0xFF) {
                    out.write(0x00) // Byte stuffing per ITU-T T.81 B.1.1.5
                }
            }
        }

        fun flush() {
            if (bitCount > 0) {
                val padBits = 8 - bitCount
                val byteVal = ((bitBuffer shl padBits) or ((1 shl padBits) - 1)) and 0xFF
                out.write(byteVal)
                if (byteVal == 0xFF) {
                    out.write(0x00)
                }
                bitBuffer = 0
                bitCount = 0
            }
        }
    }
}

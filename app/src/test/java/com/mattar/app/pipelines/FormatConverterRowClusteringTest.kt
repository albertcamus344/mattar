package com.mattar.app.pipelines

import com.mattar.app.model.PdfTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class FormatConverterRowClusteringTest {
    private val converter = FormatConverter(context = null, textBackend = null)

    private fun block(id: String, x: Float, y: Float, text: String = id): PdfTextBlock =
        PdfTextBlock(
            id = id,
            pageIndex = 0,
            text = text,
            x = x,
            y = y,
            width = 40f,
            height = 10f,
            fontSize = 10f,
            fontName = "Helvetica",
            lineCount = 1,
            baseline = y + 8f,
        )

    private fun baselineClusterBlocksIntoRows(
        blocks: List<PdfTextBlock>,
        tolerancePt: Float = 7f,
    ): List<List<PdfTextBlock>> {
        if (blocks.isEmpty()) return emptyList()
        val sorted = blocks.sortedWith(compareBy<PdfTextBlock> { it.y }.thenBy { it.x })
        val rows = mutableListOf<MutableList<PdfTextBlock>>()

        for (blk in sorted) {
            val matchingRow = rows.lastOrNull { row ->
                val avgY = row.map { it.y }.average().toFloat()
                abs(blk.y - avgY) <= tolerancePt
            }
            if (matchingRow != null) {
                matchingRow.add(blk)
            } else {
                rows.add(mutableListOf(blk))
            }
        }
        return rows.map { it.sortedBy { b -> b.x } }
    }

    @Test
    fun clusterBlocksIntoRows_matchesBaselineAlgorithmAcrossEdgeCases() {
        val cases = listOf(
            // Empty
            emptyList(),
            // Single block
            listOf(block("single", 10f, 20f)),
            // Tie y values with out-of-order x
            listOf(
                block("c", 300f, 100f),
                block("a", 50f, 100f),
                block("b", 150f, 100f),
            ),
            // Boundary tolerances 6f and 7f
            listOf(
                block("r0_0", 10f, 100f),
                block("r0_6", 80f, 106f),
                block("r0_7", 150f, 107f),
                block("r1_0", 20f, 114.01f),
                block("r1_6", 90f, 120.01f),
            ),
            // NaN coordinates mixed with finite rows
            listOf(
                block("nan1", 10f, Float.NaN),
                block("b1", 200f, 50f),
                block("b2", 40f, 53f),
                block("nan2", 5f, Float.NaN),
                block("b3", 90f, 80f),
            ),
            // Dense multi-column jittered grid
            buildList {
                val rng = Random(42)
                for (r in 0 until 80) {
                    val baseY = r * 14f
                    for (c in 0 until 8) {
                        add(
                            block(
                                id = "r${r}_c$c",
                                x = c * 65f + rng.nextFloat() * 4f,
                                y = baseY + (rng.nextFloat() - 0.5f) * 5.5f,
                            ),
                        )
                    }
                }
            }.shuffled(Random(99)),
        )

        for (tolerance in listOf(6f, 7f)) {
            for (input in cases) {
                val expected = baselineClusterBlocksIntoRows(input, tolerancePt = tolerance)
                val actual = converter.clusterBlocksIntoRows(input, tolerancePt = tolerance)
                assertEquals("Row count mismatch for tolerance=$tolerance", expected.size, actual.size)
                for (i in expected.indices) {
                    assertEquals(
                        "Row $i mismatch for tolerance=$tolerance",
                        expected[i].map { it.id },
                        actual[i].map { it.id },
                    )
                }
            }
        }
    }

    @Test
    fun clusterBlocksIntoRows_scalesNearLinearlyOnDensePages() {
        fun makeGrid(rows: Int, cols: Int): List<PdfTextBlock> = buildList(rows * cols) {
            for (r in 0 until rows) {
                val baseY = r * 15f
                for (c in 0 until cols) {
                    add(block("b_${r}_$c", x = (cols - 1 - c) * 50f, y = baseY + (c % 3) * 0.5f))
                }
            }
        }

        val small = makeGrid(rows = 100, cols = 5) // 500 blocks
        val medium = makeGrid(rows = 200, cols = 5) // 1,000 blocks
        val large = makeGrid(rows = 400, cols = 5) // 2,000 blocks

        // Warmup
        repeat(5) {
            converter.clusterBlocksIntoRows(large, tolerancePt = 6f)
            baselineClusterBlocksIntoRows(small, tolerancePt = 6f)
        }

        fun medianNs(iterations: Int, action: () -> Unit): Long {
            val times = LongArray(iterations)
            for (i in 0 until iterations) {
                val start = System.nanoTime()
                action()
                times[i] = System.nanoTime() - start
            }
            times.sort()
            return times[iterations / 2]
        }

        val optSmallNs = medianNs(9) { converter.clusterBlocksIntoRows(small, tolerancePt = 6f) }
        val optLargeNs = medianNs(9) { converter.clusterBlocksIntoRows(large, tolerancePt = 6f) }
        val baselineLargeNs = medianNs(5) { baselineClusterBlocksIntoRows(large, tolerancePt = 6f) }

        // 4x rows should not exhibit quadratic (16x) slowdown; allow generous CI jitter margin (< 10x).
        val scalingRatio = optLargeNs.toDouble() / optSmallNs.coerceAtLeast(1L).toDouble()
        assertTrue(
            "Expected near-linear scaling for 4x rows (small=${optSmallNs}ns, large=${optLargeNs}ns, ratio=$scalingRatio)",
            scalingRatio < 10.0,
        )
        assertTrue(
            "Expected optimized clustering (${optLargeNs}ns) to outperform baseline (${baselineLargeNs}ns) on 2,000 blocks",
            optLargeNs < baselineLargeNs,
        )

        // Verify medium grid still produces exact row/column counts
        val medRows = converter.clusterBlocksIntoRows(medium, tolerancePt = 6f)
        assertEquals(200, medRows.size)
        assertTrue(medRows.all { it.size == 5 })
    }
}

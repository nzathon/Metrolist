package com.metrolist.shared.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal class QrMatrix(
    val size: Int,
    private val modules: BooleanArray,
) {
    operator fun get(
        x: Int,
        y: Int,
    ): Boolean = modules[y * size + x]
}

@Composable
internal fun QrCodeImage(
    content: String,
    modifier: Modifier = Modifier,
    qrSize: Dp = 160.dp,
) {
    val matrix = remember(content) { QrCodeEncoder.encode(content) } ?: return
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier,
    ) {
        Canvas(
            modifier =
                Modifier
                    .padding(10.dp)
                    .size(qrSize),
        ) {
            val cellSize = size.width / matrix.size.toFloat()
            val drawSize = Size(cellSize + 0.35f, cellSize + 0.35f)
            for (y in 0 until matrix.size) {
                for (x in 0 until matrix.size) {
                    if (matrix[x, y]) {
                        drawRect(
                            color = Color(0xFF0B0D12),
                            topLeft = Offset(x * cellSize, y * cellSize),
                            size = drawSize,
                        )
                    }
                }
            }
        }
    }
}

internal object QrCodeEncoder {
    private data class VersionSpec(
        val version: Int,
        val totalDataBytes: Int,
        val ecPerBlock: Int,
        val g1Blocks: Int,
        val g1DataBytes: Int,
        val g2Blocks: Int,
        val g2DataBytes: Int,
        val alignmentCoords: IntArray,
    )

    // ISO/IEC 18004 Error Correction Level M specs for Versions 1..12.
    private val VERSION_SPECS =
        listOf(
            VersionSpec(1, 16, 10, 1, 16, 0, 0, intArrayOf()),
            VersionSpec(2, 28, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
            VersionSpec(3, 44, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
            VersionSpec(4, 64, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
            VersionSpec(5, 86, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
            VersionSpec(6, 108, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
            VersionSpec(7, 124, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
            VersionSpec(8, 154, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
            VersionSpec(9, 182, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
            VersionSpec(10, 216, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
            VersionSpec(11, 254, 30, 1, 50, 4, 51, intArrayOf(6, 30, 54)),
            VersionSpec(12, 290, 22, 6, 36, 2, 37, intArrayOf(6, 32, 58)),
        )

    fun encode(text: String): QrMatrix? {
        val dataBytes = text.encodeToByteArray()
        val spec =
            VERSION_SPECS.firstOrNull { candidate ->
                val charCountBits = if (candidate.version <= 9) 8 else 16
                val headerBits = 4 + charCountBits
                val totalPayloadBits = headerBits + dataBytes.size * 8
                totalPayloadBits <= candidate.totalDataBytes * 8
            } ?: return null

        val codewords = buildDataCodewords(dataBytes, spec)
        val interleaved = interleaveWithEc(codewords, spec)
        val size = 17 + spec.version * 4

        val functionMask = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)
        placeFunctionPatterns(size, spec, baseModules, functionMask)
        placeDataBits(size, interleaved, baseModules, functionMask)

        var bestPenalty = Int.MAX_VALUE
        var bestGrid = BooleanArray(size * size)
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, candidate, functionMask, mask)
            placeFormatInfo(size, candidate, mask)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestGrid = candidate
            }
        }
        return QrMatrix(size, bestGrid)
    }

    private fun buildDataCodewords(
        dataBytes: ByteArray,
        spec: VersionSpec,
    ): IntArray {
        val capacityBits = spec.totalDataBytes * 8
        val bits = ArrayList<Int>(capacityBits)

        fun appendBits(
            value: Int,
            count: Int,
        ) {
            for (i in (count - 1) downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }

        appendBits(0b0100, 4)
        appendBits(dataBytes.size, if (spec.version <= 9) 8 else 16)
        for (b in dataBytes) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val terminatorBits = minOf(4, capacityBits - bits.size)
        repeat(terminatorBits) { bits.add(0) }
        while (bits.size % 8 != 0) {
            bits.add(0)
        }
        val out = IntArray(spec.totalDataBytes)
        var byteIdx = 0
        var bitIdx = 0
        while (bitIdx < bits.size) {
            var v = 0
            for (k in 0 until 8) {
                v = (v shl 1) or bits[bitIdx + k]
            }
            out[byteIdx++] = v
            bitIdx += 8
        }
        var padToggle = true
        while (byteIdx < spec.totalDataBytes) {
            out[byteIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }
        return out
    }

    private fun interleaveWithEc(
        dataCodewords: IntArray,
        spec: VersionSpec,
    ): IntArray {
        val totalBlocks = spec.g1Blocks + spec.g2Blocks
        val dataBlocks = ArrayList<IntArray>(totalBlocks)
        val ecBlocks = ArrayList<IntArray>(totalBlocks)
        val divisor = reedSolomonDivisor(spec.ecPerBlock)

        var offset = 0
        repeat(spec.g1Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g1DataBytes)
            offset += spec.g1DataBytes
            dataBlocks.add(block)
            ecBlocks.add(reedSolomonRemainder(block, divisor))
        }
        repeat(spec.g2Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g2DataBytes)
            offset += spec.g2DataBytes
            dataBlocks.add(block)
            ecBlocks.add(reedSolomonRemainder(block, divisor))
        }

        val maxDataLen = maxOf(spec.g1DataBytes, spec.g2DataBytes)
        val result = IntArray(spec.totalDataBytes + totalBlocks * spec.ecPerBlock)
        var pos = 0
        for (i in 0 until maxDataLen) {
            for (b in dataBlocks) {
                if (i < b.size) result[pos++] = b[i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) {
                result[pos++] = ec[i]
            }
        }
        return result
    }

    private fun reedSolomonDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMultiply(result[j], root)
                if (j + 1 < degree) {
                    result[j] = result[j] xor result[j + 1]
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonRemainder(
        data: IntArray,
        divisor: IntArray,
    ): IntArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = b xor result[0]
            for (i in 0 until result.size - 1) {
                result[i] = result[i + 1]
            }
            result[result.size - 1] = 0
            for (i in divisor.indices) {
                result[i] = result[i] xor gfMultiply(divisor[i], factor)
            }
        }
        return result
    }

    private fun gfMultiply(
        x: Int,
        y: Int,
    ): Int {
        var a = x
        var b = y
        var r = 0
        repeat(8) {
            if ((b and 1) != 0) r = r xor a
            val hi = (a and 0x80) != 0
            a = (a shl 1) and 0xFF
            if (hi) a = a xor 0x1D
            b = b ushr 1
        }
        return r
    }

    private fun placeFunctionPatterns(
        size: Int,
        spec: VersionSpec,
        modules: BooleanArray,
        isFunc: BooleanArray,
    ) {
        fun setFunc(
            x: Int,
            y: Int,
            dark: Boolean,
        ) {
            if (x in 0 until size && y in 0 until size) {
                modules[y * size + x] = dark
                isFunc[y * size + x] = true
            }
        }

        for (i in 0 until size) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        fun drawFinder(
            cx: Int,
            cy: Int,
        ) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(abs(dx), abs(dy))
                    val x = cx + dx
                    val y = cy + dy
                    if (x in 0 until size && y in 0 until size) {
                        setFunc(x, y, dist != 2 && dist != 4)
                    }
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        val coords = spec.alignmentCoords
        for (i in coords.indices) {
            for (j in coords.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == coords.lastIndex) || (i == coords.lastIndex && j == 0)) {
                    continue
                }
                val cx = coords[i]
                val cy = coords[j]
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        setFunc(cx + dx, cy + dy, maxOf(abs(dx), abs(dy)) != 1)
                    }
                }
            }
        }

        setFunc(8, size - 8, true)

        for (i in 0..8) {
            if (i != 6) {
                setFunc(8, i, false)
                setFunc(i, 8, false)
            }
        }
        for (i in 0..7) {
            setFunc(size - 1 - i, 8, false)
        }
        for (i in 0..6) {
            setFunc(8, size - 1 - i, false)
        }

        if (spec.version >= 7) {
            var rem = spec.version
            repeat(12) {
                rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            }
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(a, b, dark)
                setFunc(b, a, dark)
            }
        }
    }

    private fun placeDataBits(
        size: Int,
        codewords: IntArray,
        modules: BooleanArray,
        isFunc: BooleanArray,
    ) {
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunc[y * size + x] && bitIndex < totalBits) {
                        val byteVal = codewords[bitIndex ushr 3]
                        val bit = (byteVal ushr (7 - (bitIndex and 7))) and 1
                        modules[y * size + x] = bit != 0
                        bitIndex++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(
        size: Int,
        modules: BooleanArray,
        isFunc: BooleanArray,
        mask: Int,
    ) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (isFunc[y * size + x]) continue
                val invert =
                    when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> (x / 3 + y / 2) % 2 == 0
                        5 -> (x * y) % 2 + (x * y) % 3 == 0
                        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                        7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                        else -> false
                    }
                if (invert) {
                    val idx = y * size + x
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun placeFormatInfo(
        size: Int,
        modules: BooleanArray,
        mask: Int,
    ) {
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) {
            modules[i * size + 8] = ((bits ushr i) and 1) != 0
        }
        modules[7 * size + 8] = ((bits ushr 6) and 1) != 0
        modules[8 * size + 8] = ((bits ushr 7) and 1) != 0
        modules[8 * size + 7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) {
            modules[8 * size + (14 - i)] = ((bits ushr i) and 1) != 0
        }

        for (i in 0..7) {
            modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) != 0
        }
        for (i in 8..14) {
            modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) != 0
        }
    }

    private fun computePenalty(
        size: Int,
        modules: BooleanArray,
    ): Int {
        var penalty = 0
        for (y in 0 until size) {
            var runColor = false
            var runLen = 0
            for (x in 0 until size) {
                val c = modules[y * size + x]
                if (x == 0 || c != runColor) {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                } else {
                    runLen++
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = false
            var runLen = 0
            for (y in 0 until size) {
                val c = modules[y * size + x]
                if (y == 0 || c != runColor) {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                } else {
                    runLen++
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }
        fun hasFinderPattern(
            start: Int,
            step: Int,
            count: Int,
        ): Int {
            var hits = 0
            val pat1 = intArrayOf(1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0)
            val pat2 = intArrayOf(0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1)
            for (i in 0..count - 11) {
                var p1 = true
                var p2 = true
                for (k in 0 until 11) {
                    val v = if (modules[start + (i + k) * step]) 1 else 0
                    if (v != pat1[k]) p1 = false
                    if (v != pat2[k]) p2 = false
                }
                if (p1 || p2) hits++
            }
            return hits
        }
        for (y in 0 until size) {
            penalty += 40 * hasFinderPattern(y * size, 1, size)
        }
        for (x in 0 until size) {
            penalty += 40 * hasFinderPattern(x, size, size)
        }
        var darkCount = 0
        for (m in modules) if (m) darkCount++
        val total = modules.size
        val k = abs(darkCount * 20 - total * 10) / total
        penalty += k * 10
        return penalty
    }
}

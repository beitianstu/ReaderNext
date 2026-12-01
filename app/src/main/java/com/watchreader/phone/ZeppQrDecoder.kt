package com.watchreader.phone

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin ISO/IEC 18004 Version 1 (21x21) QR code decoder (zero external dependencies).
 * Supports L/M/Q/H error correction via GF(256) Reed-Solomon, all 8 masks, Alphanumeric and Byte modes,
 * and arbitrary 90-degree rotations / slight perspective tilt from phone camera frames.
 */
internal object ZeppQrDecoder {
    private const val SIZE = 21
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ \$%*+-./:"

    // GF(256) with primitive polynomial 0x11d
    private val expTable = IntArray(512)
    private val logTable = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            expTable[i] = x
            logTable[x] = i
            x = (x shl 1) xor (if ((x and 0x80) != 0) 0x11d else 0)
        }
        for (i in 255 until 512) expTable[i] = expTable[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else expTable[logTable[a] + logTable[b]]

    private fun gfInv(a: Int): Int = expTable[255 - logTable[a]]

    // Format info lookup table: 32 valid 15-bit format words (index = (ecBits shl 3) or mask)
    private val formatWords = IntArray(32) { idx ->
        var rem = idx shl 10
        for (bit in 14 downTo 10) {
            if ((rem and (1 shl bit)) != 0) rem = rem xor (0x537 shl (bit - 10))
        }
        ((idx shl 10) or rem) xor 0x5412
    }

    // Version 1 data codeword counts by EC format bits: 01=L(19), 00=M(16), 11=Q(13), 10=H(9)
    private fun dataCodewordsForEcBits(ecBits: Int): Int = when (ecBits) {
        1 -> 19
        0 -> 16
        3 -> 13
        2 -> 9
        else -> 16
    }

    /** Decode a Version 1 QR code from an 8-bit grayscale Y-plane frame. */
    fun decodeLuma(luma: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
        if (width < 21 || height < 21 || luma.size < (height - 1) * rowStride + width) return null
        // Downsample large camera frames so finder search stays under ~15ms on mobile CPUs.
        val step = max(1, min(width, height) / 360)
        val sw = width / step
        val sh = height / step
        if (sw < 21 || sh < 21) return null

        val gray = IntArray(sw * sh)
        for (y in 0 until sh) {
            val srcRow = y * step * rowStride
            val dstRow = y * sw
            for (x in 0 until sw) {
                gray[dstRow + x] = luma[srcRow + x * step].toInt() and 0xFF
            }
        }
        val binary = adaptiveBinarize(gray, sw, sh)
        val centers = findFinderCenters(binary, sw, sh)
        if (centers.size < 3) return null

        // Try top combinations of 3 finder centers (usually just 1).
        val limit = min(centers.size, 6)
        for (i in 0 until limit) {
            for (j in i + 1 until limit) {
                for (k in j + 1 until limit) {
                    val ordered = orderFinderTriple(centers[i], centers[j], centers[k]) ?: continue
                    val matrix = sampleGrid(binary, sw, sh, ordered.topLeft, ordered.topRight, ordered.bottomLeft)
                    val decoded = decodeMatrix(matrix)
                    if (decoded != null) return decoded
                }
            }
        }
        return null
    }

    /** Decode directly from a 21x21 boolean matrix (true = dark). */
    fun decodeMatrix(matrix: Array<BooleanArray>): String? {
        if (matrix.size != SIZE || matrix.any { it.size != SIZE }) return null
        // Try all 4 orientations in case caller passed a rotated matrix.
        var current = matrix
        repeat(4) {
            decodeOrientedMatrix(current)?.let { return it }
            current = rotate90(current)
        }
        return null
    }

    private fun decodeOrientedMatrix(matrix: Array<BooleanArray>): String? {
        // Read both copies of 15-bit format info and pick closest valid BCH codeword (distance <= 3).
        var fmtA = 0
        var fmtB = 0
        for (i in 0 until 15) {
            val bitA = if (i < 8) {
                matrix[if (i < 6) i else i + 1][8]
            } else {
                matrix[8][if (i == 8) 7 else 14 - i]
            }
            val bitB = if (i < 8) {
                matrix[8][SIZE - 1 - i]
            } else {
                matrix[SIZE - 15 + i][8]
            }
            if (bitA) fmtA = fmtA or (1 shl i)
            if (bitB) fmtB = fmtB or (1 shl i)
        }
        val formatIdx = bestFormatIndex(fmtA, fmtB) ?: return null
        val ecBits = (formatIdx ushr 3) and 3
        val mask = formatIdx and 7
        val dataCount = dataCodewordsForEcBits(ecBits)
        val ecCount = 26 - dataCount

        // Extract 26 codewords (208 bits) in standard zigzag order.
        val codewords = IntArray(26)
        var bitIdx = 0
        var upwards = true
        var right = SIZE - 1
        while (right > 0) {
            if (right == 6) right--
            for (row in 0 until SIZE) {
                val y = if (upwards) SIZE - 1 - row else row
                for (dx in 0..1) {
                    val x = right - dx
                    if (isFunctionModule(x, y)) continue
                    val dark = matrix[y][x] xor maskBit(mask, x, y)
                    if (dark && bitIdx < 208) {
                        codewords[bitIdx ushr 3] = codewords[bitIdx ushr 3] or (1 shl (7 - (bitIdx and 7)))
                    }
                    bitIdx++
                }
            }
            upwards = !upwards
            right -= 2
        }

        if (!rsCorrect(codewords, ecCount)) return null
        return parsePayload(codewords, dataCount)
    }

    private fun bestFormatIndex(fmtA: Int, fmtB: Int): Int? {
        var bestIdx = -1
        var bestDist = 4
        for (idx in formatWords.indices) {
            val w = formatWords[idx]
            val dA = Integer.bitCount(w xor fmtA)
            if (dA < bestDist) {
                bestDist = dA
                bestIdx = idx
            }
            val dB = Integer.bitCount(w xor fmtB)
            if (dB < bestDist) {
                bestDist = dB
                bestIdx = idx
            }
        }
        return if (bestIdx >= 0) bestIdx else null
    }

    private fun isFunctionModule(x: Int, y: Int): Boolean {
        if (x <= 8 && y <= 8) return true
        if (x >= SIZE - 8 && y <= 8) return true
        if (x <= 8 && y >= SIZE - 8) return true
        if (x == 6 || y == 6) return true
        return false
    }

    private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((y / 2) + (x / 3)) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
        else -> false
    }

    /** Berlekamp-Massey + Chien search + Forney RS error correction in-place. */
    private fun rsCorrect(received: IntArray, ecCount: Int): Boolean {
        val n = received.size
        val syndromes = IntArray(ecCount)
        var hasError = false
        for (i in 0 until ecCount) {
            var eval = 0
            val alphaI = expTable[i]
            for (c in received) eval = gfMul(eval, alphaI) xor c
            syndromes[i] = eval
            if (eval != 0) hasError = true
        }
        if (!hasError) return true

        // Berlekamp-Massey for error locator polynomial sigma
        var sigma = intArrayOf(1)
        var oldSigma = intArrayOf(1)
        for (i in 0 until ecCount) {
            var delta = syndromes[i]
            for (j in 1 until sigma.size) {
                delta = delta xor gfMul(sigma[j], syndromes[i - j])
            }
            oldSigma = IntArray(oldSigma.size + 1) { if (it == 0) 0 else oldSigma[it - 1] }
            if (delta != 0) {
                if (oldSigma.size > sigma.size) {
                    val newSigma = IntArray(oldSigma.size) { gfMul(oldSigma[it], delta) }
                    oldSigma = IntArray(sigma.size) { gfMul(sigma[it], gfInv(delta)) }
                    sigma = newSigma
                }
                val next = IntArray(max(sigma.size, oldSigma.size))
                for (k in sigma.indices) next[k] = next[k] xor sigma[k]
                for (k in oldSigma.indices) next[k] = next[k] xor gfMul(delta, oldSigma[k])
                sigma = next
            }
        }
        val numErrors = sigma.size - 1
        if (numErrors <= 0 || numErrors > ecCount / 2) return false

        // Chien search for error positions
        val errorPositions = ArrayList<Int>(numErrors)
        val errorLocators = ArrayList<Int>(numErrors)
        for (pos in 0 until n) {
            val invX = expTable[255 - pos]
            var eval = 0
            var pow = 1
            for (coef in sigma) {
                eval = eval xor gfMul(coef, pow)
                pow = gfMul(pow, invX)
            }
            if (eval == 0) {
                errorPositions.add(n - 1 - pos)
                errorLocators.add(expTable[pos])
            }
        }
        if (errorPositions.size != numErrors) return false

        // Error evaluator polynomial omega = (S * sigma) mod x^ecCount
        val omega = IntArray(ecCount)
        for (i in 0 until ecCount) {
            var sum = 0
            for (j in 0 until min(sigma.size, i + 1)) {
                sum = sum xor gfMul(sigma[j], syndromes[i - j])
            }
            omega[i] = sum
        }

        // Forney algorithm for error magnitudes
        for (idx in 0 until numErrors) {
            val x = errorLocators[idx]
            val invX = gfInv(x)
            var num = 0
            var pow = 1
            for (i in 0 until numErrors) {
                num = num xor gfMul(omega[i], pow)
                pow = gfMul(pow, invX)
            }
            var den = 0
            pow = 1
            var i = 1
            while (i < sigma.size) {
                den = den xor gfMul(sigma[i], pow)
                pow = gfMul(pow, gfMul(invX, invX))
                i += 2
            }
            if (den == 0) return false
            val magnitude = gfMul(x, gfMul(num, gfInv(den)))
            received[errorPositions[idx]] = received[errorPositions[idx]] xor magnitude
        }

        // Re-verify syndromes are all zero
        for (i in 0 until ecCount) {
            var eval = 0
            val alphaI = expTable[i]
            for (c in received) eval = gfMul(eval, alphaI) xor c
            if (eval != 0) return false
        }
        return true
    }

    private fun parsePayload(codewords: IntArray, dataCount: Int): String? {
        val totalBits = dataCount * 8
        var bitPos = 0
        fun readBits(count: Int): Int? {
            if (bitPos + count > totalBits) return null
            var v = 0
            repeat(count) {
                val b = (codewords[bitPos ushr 3] ushr (7 - (bitPos and 7))) and 1
                v = (v shl 1) or b
                bitPos++
            }
            return v
        }

        val out = StringBuilder()
        while (bitPos + 4 <= totalBits) {
            val mode = readBits(4) ?: break
            when (mode) {
                0 -> break // Terminator
                2 -> { // Alphanumeric
                    val count = readBits(9) ?: return null
                    var remaining = count
                    while (remaining >= 2) {
                        val pair = readBits(11) ?: return null
                        val a = pair / 45
                        val b = pair % 45
                        if (a >= ALPHABET.length || b >= ALPHABET.length) return null
                        out.append(ALPHABET[a]).append(ALPHABET[b])
                        remaining -= 2
                    }
                    if (remaining == 1) {
                        val single = readBits(6) ?: return null
                        if (single >= ALPHABET.length) return null
                        out.append(ALPHABET[single])
                    }
                }
                4 -> { // Byte (UTF-8)
                    val count = readBits(8) ?: return null
                    val bytes = ByteArray(count)
                    for (i in 0 until count) {
                        bytes[i] = (readBits(8) ?: return null).toByte()
                    }
                    out.append(String(bytes, Charsets.UTF_8))
                }
                else -> return null
            }
        }
        return out.toString().takeIf { it.isNotEmpty() }
    }

    private fun adaptiveBinarize(gray: IntArray, w: Int, h: Int): BooleanArray {
        val integral = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            val src = y * w
            val prev = y * (w + 1)
            val curr = (y + 1) * (w + 1)
            for (x in 0 until w) {
                rowSum += gray[src + x]
                integral[curr + x + 1] = integral[prev + x + 1] + rowSum
            }
        }
        val radius = max(6, min(w, h) / 14)
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            val rowOff = y * w
            val i0 = y0 * (w + 1)
            val i1 = (y1 + 1) * (w + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                val sum = integral[i1 + x1 + 1] - integral[i0 + x1 + 1] - integral[i1 + x0] + integral[i0 + x0]
                out[rowOff + x] = gray[rowOff + x] * area < sum * 9 / 10
            }
        }
        return out
    }

    private data class Finder(var x: Double, var y: Double, var moduleSize: Double, var count: Int)
    private data class OrderedTriple(val topLeft: Finder, val topRight: Finder, val bottomLeft: Finder)

    private fun findFinderCenters(bin: BooleanArray, w: Int, h: Int): List<Finder> {
        val found = ArrayList<Finder>()
        val runs = IntArray(5)
        val rowStep = max(1, h / 180)
        var y = 0
        while (y < h) {
            runs.fill(0)
            var state = 0
            val rowOff = y * w
            for (x in 0 until w) {
                val dark = bin[rowOff + x]
                if (dark) {
                    if ((state and 1) == 1) state++
                    runs[state]++
                } else {
                    if ((state and 1) == 0) {
                        if (state == 4) {
                            if (isFinderRatio(runs)) {
                                handlePossibleCenter(bin, w, h, runs, y, x, found)
                            }
                            runs[0] = runs[2]
                            runs[1] = runs[3]
                            runs[2] = runs[4]
                            runs[3] = 1
                            runs[4] = 0
                            state = 3
                        } else {
                            state++
                            runs[state]++
                        }
                    } else {
                        runs[state]++
                    }
                }
            }
            if (state == 4 && isFinderRatio(runs)) {
                handlePossibleCenter(bin, w, h, runs, y, w, found)
            }
            y += rowStep
        }
        return found.sortedByDescending { it.count }
    }

    private fun isFinderRatio(runs: IntArray): Boolean {
        val total = runs[0] + runs[1] + runs[2] + runs[3] + runs[4]
        if (total < 7) return false
        val mod = total / 7.0
        val tol = mod * 0.65
        return abs(mod - runs[0]) < tol &&
            abs(mod - runs[1]) < tol &&
            abs(3.0 * mod - runs[2]) < 3.0 * tol &&
            abs(mod - runs[3]) < tol &&
            abs(mod - runs[4]) < tol
    }

    private fun centerFromEnd(runs: IntArray, end: Int): Double =
        end - runs[4] - runs[3] - runs[2] / 2.0

    private fun handlePossibleCenter(
        bin: BooleanArray,
        w: Int,
        h: Int,
        runs: IntArray,
        row: Int,
        endCol: Int,
        found: MutableList<Finder>,
    ) {
        val total = runs[0] + runs[1] + runs[2] + runs[3] + runs[4]
        val estX = centerFromEnd(runs, endCol)
        val cx = estX.toInt().coerceIn(0, w - 1)
        val estY = crossCheckVertical(bin, w, h, row, cx, runs[2], total) ?: return
        val cy = estY.toInt().coerceIn(0, h - 1)
        val confirmedX = crossCheckHorizontal(bin, w, h, cy, cx, runs[2], total) ?: return
        val modSize = total / 7.0

        for (existing in found) {
            val d = hypot(existing.x - confirmedX, existing.y - estY)
            if (d <= max(10.0, existing.moduleSize * 2.5) && abs(existing.moduleSize - modSize) <= max(1.5, existing.moduleSize * 0.4)) {
                val n = existing.count + 1
                existing.x = (existing.x * existing.count + confirmedX) / n
                existing.y = (existing.y * existing.count + estY) / n
                existing.moduleSize = (existing.moduleSize * existing.count + modSize) / n
                existing.count = n
                return
            }
        }
        found.add(Finder(confirmedX, estY, modSize, 1))
    }

    private fun crossCheckVertical(bin: BooleanArray, w: Int, h: Int, startRow: Int, col: Int, maxCenter: Int, origTotal: Int): Double? {
        val runs = IntArray(5)
        var r = startRow
        while (r >= 0 && bin[r * w + col]) { runs[2]++; r-- }
        if (r < 0) return null
        while (r >= 0 && !bin[r * w + col] && runs[1] <= maxCenter) { runs[1]++; r-- }
        if (r < 0 || runs[1] > maxCenter) return null
        while (r >= 0 && bin[r * w + col] && runs[0] <= maxCenter) { runs[0]++; r-- }
        if (runs[0] > maxCenter) return null
        r = startRow + 1
        while (r < h && bin[r * w + col]) { runs[2]++; r++ }
        if (r == h) return null
        while (r < h && !bin[r * w + col] && runs[3] < maxCenter) { runs[3]++; r++ }
        if (r == h || runs[3] >= maxCenter) return null
        while (r < h && bin[r * w + col] && runs[4] < maxCenter) { runs[4]++; r++ }
        if (runs[4] >= maxCenter) return null
        val total = runs[0] + runs[1] + runs[2] + runs[3] + runs[4]
        if (5 * abs(total - origTotal) >= 2 * origTotal) return null
        return if (isFinderRatio(runs)) centerFromEnd(runs, r) else null
    }

    private fun crossCheckHorizontal(bin: BooleanArray, w: Int, h: Int, row: Int, startCol: Int, maxCenter: Int, origTotal: Int): Double? {
        val runs = IntArray(5)
        val off = row * w
        var c = startCol
        while (c >= 0 && bin[off + c]) { runs[2]++; c-- }
        if (c < 0) return null
        while (c >= 0 && !bin[off + c] && runs[1] <= maxCenter) { runs[1]++; c-- }
        if (c < 0 || runs[1] > maxCenter) return null
        while (c >= 0 && bin[off + c] && runs[0] <= maxCenter) { runs[0]++; c-- }
        if (runs[0] > maxCenter) return null
        c = startCol + 1
        while (c < w && bin[off + c]) { runs[2]++; c++ }
        if (c == w) return null
        while (c < w && !bin[off + c] && runs[3] < maxCenter) { runs[3]++; c++ }
        if (c == w || runs[3] >= maxCenter) return null
        while (c < w && bin[off + c] && runs[4] < maxCenter) { runs[4]++; c++ }
        if (runs[4] >= maxCenter) return null
        val total = runs[0] + runs[1] + runs[2] + runs[3] + runs[4]
        if (5 * abs(total - origTotal) >= 2 * origTotal) return null
        return if (isFinderRatio(runs)) centerFromEnd(runs, c) else null
    }

    private fun orderFinderTriple(a: Finder, b: Finder, c: Finder): OrderedTriple? {
        val ab = hypot(a.x - b.x, a.y - b.y)
        val bc = hypot(b.x - c.x, b.y - c.y)
        val ca = hypot(c.x - a.x, c.y - a.y)
        val (tl, p1, p2) = when {
            bc >= ab && bc >= ca -> Triple(a, b, c)
            ca >= ab && ca >= bc -> Triple(b, a, c)
            else -> Triple(c, a, b)
        }
        val d1 = hypot(p1.x - tl.x, p1.y - tl.y)
        val d2 = hypot(p2.x - tl.x, p2.y - tl.y)
        if (d1 < 14.0 || d2 < 14.0) return null
        if (max(d1, d2) / min(d1, d2) > 1.35) return null
        val cross = (p1.x - tl.x) * (p2.y - tl.y) - (p1.y - tl.y) * (p2.x - tl.x)
        return if (cross > 0) OrderedTriple(tl, p1, p2) else OrderedTriple(tl, p2, p1)
    }

    private fun sampleGrid(
        bin: BooleanArray,
        w: Int,
        h: Int,
        tl: Finder,
        tr: Finder,
        bl: Finder,
    ): Array<BooleanArray> {
        // Finder centers sit at module coordinates (3.5, 3.5), (17.5, 3.5), (3.5, 17.5) -> span = 14 modules.
        val ux = (tr.x - tl.x) / 14.0
        val uy = (tr.y - tl.y) / 14.0
        val vx = (bl.x - tl.x) / 14.0
        val vy = (bl.y - tl.y) / 14.0
        return Array(SIZE) { row ->
            BooleanArray(SIZE) { col ->
                val dx = col - 3.0
                val dy = row - 3.0
                val px = (tl.x + dx * ux + dy * vx).roundToInt().coerceIn(0, w - 1)
                val py = (tl.y + dx * uy + dy * vy).roundToInt().coerceIn(0, h - 1)
                bin[py * w + px]
            }
        }
    }

    private fun rotate90(m: Array<BooleanArray>): Array<BooleanArray> =
        Array(SIZE) { y -> BooleanArray(SIZE) { x -> m[SIZE - 1 - x][y] } }

    /** Reference V1-M encoder (mirrors WatchReader zepp/lib/qr-v1.js) for unit-test round-trip checks. */
    internal fun encodeQrV1M(text: String): Array<BooleanArray> {
        require(text.length <= 20)
        val words = IntArray(26)
        var bit = 0
        fun append(value: Int, width: Int) {
            for (i in width - 1 downTo 0) {
                if (((value ushr i) and 1) != 0) words[bit ushr 3] = words[bit ushr 3] or (1 shl (7 - (bit and 7)))
                bit++
            }
        }
        append(2, 4)
        append(text.length, 9)
        var idx = 0
        while (idx < text.length) {
            val a = ALPHABET.indexOf(text[idx])
            val hasB = idx + 1 < text.length
            val b = if (hasB) ALPHABET.indexOf(text[idx + 1]) else 0
            require(a >= 0 && b >= 0)
            append(if (hasB) a * 45 + b else a, if (hasB) 11 else 6)
            idx += 2
        }
        bit = ((min(128, bit + 4) + 7) / 8) * 8
        var pad = 0xec
        while (bit < 128) {
            append(pad, 8)
            pad = pad xor 0xfd
        }
        val gen = intArrayOf(216, 194, 159, 111, 199, 94, 95, 113, 157, 193)
        for (i in 0 until 16) {
            val factor = words[i] xor words[16]
            for (j in 0 until 10) {
                words[16 + j] = (if (j < 9) words[17 + j] else 0) xor gfMul(factor, gen[j])
            }
        }
        val cells = Array(SIZE) { IntArray(SIZE) { -1 } }
        for (i in 8..12) {
            cells[6][i] = 1 - (i % 2)
            cells[i][6] = 1 - (i % 2)
        }
        fun finder(cx: Int, cy: Int) {
            for (y in max(0, cy - 4)..min(SIZE - 1, cy + 4)) {
                for (x in max(0, cx - 4)..min(SIZE - 1, cx + 4)) {
                    val r = max(abs(x - cx), abs(y - cy))
                    cells[y][x] = if (r != 2 && r != 4) 1 else 0
                }
            }
        }
        finder(3, 3); finder(17, 3); finder(3, 17)
        val mask = 0
        val fmt = formatWords[mask]
        for (i in 0 until 15) {
            val v = (fmt ushr i) and 1
            if (i < 8) {
                cells[if (i < 6) i else i + 1][8] = v
                cells[8][SIZE - 1 - i] = v
            } else {
                cells[8][if (i == 8) 7 else 14 - i] = v
                cells[SIZE - 15 + i][8] = v
            }
        }
        cells[13][8] = 1
        var bIdx = 0
        var upwards = true
        var right = SIZE - 1
        while (right > 0) {
            if (right == 6) right--
            for (row in 0 until SIZE) {
                val y = if (upwards) SIZE - 1 - row else row
                for (x in right downTo right - 1) {
                    if (cells[y][x] >= 0) continue
                    val raw = (words[bIdx ushr 3] ushr (7 - (bIdx and 7))) and 1
                    cells[y][x] = if (maskBit(mask, x, y)) 1 - raw else raw
                    bIdx++
                }
            }
            upwards = !upwards
            right -= 2
        }
        return Array(SIZE) { y -> BooleanArray(SIZE) { x -> cells[y][x] == 1 } }
    }
}

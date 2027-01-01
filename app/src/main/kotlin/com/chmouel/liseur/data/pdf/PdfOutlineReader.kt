// FORK(gjianbo/liseur): reads the outline and document info already stored in a PDF.
package com.chmouel.liseur.data.pdf

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Reads only what a PDF already carries: its `/Outlines` tree, the `/Info`
 * dictionary and the page tree. No OCR, no generated table of contents.
 *
 * Pure Kotlin (no Android imports) so it can be unit-tested on the JVM. Every
 * failure degrades to an empty outline; it never throws at the reader.
 */
object PdfOutlineReader {

    fun read(file: File): PdfReadResult = runCatching {
        RandomAccessFile(file, "r").use { input ->
            // Xref offsets in this parser are Ints. Rendering remains available for larger files.
            if (input.length() > Int.MAX_VALUE) return PdfReadResult()
            Parser(FileBytes(input)).read()
        }
    }.getOrDefault(PdfReadResult())

    internal fun read(bytes: ByteArray): PdfReadResult =
        runCatching { Parser(MemoryBytes(bytes)).read() }.getOrDefault(PdfReadResult())
}

private sealed interface PdfValue

private data class PdfName(val value: String) : PdfValue

private class PdfString(val bytes: ByteArray) : PdfValue

private data class PdfNum(val text: String) : PdfValue {
    val int: Int? get() = text.toIntOrNull()
}

private data class PdfRef(val num: Int, val gen: Int) : PdfValue

private class PdfArray(val items: List<PdfValue>) : PdfValue

private class PdfDict(val map: Map<String, PdfValue>) : PdfValue {
    operator fun get(key: String): PdfValue? = map[key]

    fun containsKey(key: String): Boolean = map.containsKey(key)
}

private class PdfStream(val dict: PdfDict, val start: Int, val length: Int) : PdfValue

private data object PdfNull : PdfValue

private const val MAX_STREAM_BYTES = 32 * 1024 * 1024
private const val MAX_OUTLINE_ENTRIES = 2000

private interface PdfBytes {
    val size: Int
    operator fun get(index: Int): Byte
    fun slice(start: Int, end: Int): ByteArray
    fun text(start: Int, end: Int): String {
        require(end - start <= 64 * 1024)
        return String(slice(start, end), Charsets.ISO_8859_1)
    }
}

private class MemoryBytes(private val bytes: ByteArray) : PdfBytes {
    override val size = bytes.size
    override fun get(index: Int) = bytes[index]
    override fun slice(start: Int, end: Int) = bytes.copyOfRange(start, end)
}

/** Keep only the current window. Xref jumps skip image streams without reading them. */
private class FileBytes(private val input: RandomAccessFile) : PdfBytes {
    override val size = input.length().toInt()
    private val window = ByteArray(64 * 1024)
    private var base = -window.size

    override fun get(index: Int): Byte {
        require(index in 0 until size)
        if (index < base || index - base !in window.indices) {
            base = index - index % window.size
            input.seek(base.toLong())
            input.readFully(window, 0, minOf(window.size, size - base))
        }
        return window[index - base]
    }

    override fun slice(start: Int, end: Int): ByteArray {
        require(start >= 0 && end in start..size)
        if (base >= 0 && start >= base && end - base <= window.size) {
            return window.copyOfRange(start - base, end - base)
        }
        input.seek(start.toLong())
        return ByteArray(end - start).also { input.readFully(it) }
    }
}

private class Cursor(val data: PdfBytes, var pos: Int) {
    val len: Int get() = data.size

    fun peek(): Int = if (pos < len) data[pos].toInt() and 0xFF else -1

    fun skipWhitespace() {
        while (pos < len) {
            val c = data[pos].toInt() and 0xFF
            when {
                c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32 -> pos++
                c == 37 -> {
                    pos++
                    while (pos < len && data[pos] != '\n'.code.toByte() && data[pos] != '\r'.code.toByte()) pos++
                }
                else -> return
            }
        }
    }

    fun startsWith(word: String): Boolean {
        if (pos + word.length > len) return false
        for (i in word.indices) if (data[pos + i] != word[i].code.toByte()) return false
        return true
    }

    fun readToken(): String {
        skipWhitespace()
        val start = pos
        while (pos < len) {
            val c = data[pos].toInt() and 0xFF
            if (isWhitespace(c) || isDelimiter(c)) break
            pos++
        }
        return data.text(start, pos)
    }

    private fun isWhitespace(c: Int) = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32

    private fun isDelimiter(c: Int) = c == 40 || c == 41 || c == 60 || c == 62 || c == 91 || c == 93 || c == 123 || c == 125 || c == 47 || c == 37
}

private class Parser(private val data: PdfBytes) {
    private class Entry(val offset: Int = -1, val streamObj: Int = -1, val streamIndex: Int = -1)

    private val xref = HashMap<Int, Entry>()
    private var trailer: PdfDict? = null
    private var encrypted = false
    private val cache = HashMap<Int, PdfValue>()
    private val objectStreams = HashMap<Int, Map<Int, PdfValue>>()
    private val resolving = HashSet<Int>()
    private val pageIndexByObject = HashMap<Int, Int>()
    private var pageCount = 0
    private var catalog: PdfDict? = null

    fun read(): PdfReadResult {
        val loaded = runCatching { loadXref() }.getOrElse { false }
        val info = runCatching { readInfo() }.getOrElse { PdfDocumentInfo() }
        if (!loaded) return PdfReadResult(info = info, encrypted = encrypted)
        catalog = runCatching { resolve(trailer?.get("/Root")) as? PdfDict }.getOrNull()
        runCatching { collectPages(catalog?.get("/Pages")) }
        val outline = runCatching { readOutline() }.getOrElse { emptyList() }
        return PdfReadResult(info = info, outline = outline, encrypted = encrypted, pageCount = pageCount)
    }

    // ---- cross reference ----

    private fun findStartXref(): Int? {
        val start = maxOf(0, data.size - 2048)
        val tail = data.text(start, data.size)
        val at = tail.lastIndexOf("startxref")
        if (at < 0) return null
        var i = at + "startxref".length
        while (i < tail.length && (tail[i] == ' ' || tail[i] == '\n' || tail[i] == '\r' || tail[i] == '\t')) i++
        val begin = i
        while (i < tail.length && tail[i].isDigit()) i++
        return tail.substring(begin, i).toIntOrNull()
    }

    private fun loadXref(): Boolean {
        var offset = findStartXref() ?: return false
        val seen = HashSet<Int>()
        var rounds = 0
        while (offset in 0 until data.size && seen.add(offset) && rounds++ < 64) {
            val c = Cursor(data, offset)
            c.skipWhitespace()
            if (c.startsWith("xref")) {
                c.pos += 4
                val dict = parseClassicXref(c) ?: return xref.isNotEmpty()
                mergeTrailer(dict)
                val hybrid = (resolve(dict["/XRefStm"]) as? PdfNum)?.int
                if (hybrid != null) runCatching { parseXrefStreamAt(hybrid) }
                offset = (resolve(dict["/Prev"]) as? PdfNum)?.int ?: -1
            } else {
                val objectValue = parseIndirectObjectAt(offset)
                if (objectValue !is PdfStream) return xref.isNotEmpty()
                mergeTrailer(objectValue.dict)
                parseXrefStreamData(objectValue)
                offset = (resolve(objectValue.dict["/Prev"]) as? PdfNum)?.int ?: -1
            }
        }
        return xref.isNotEmpty()
    }

    private fun parseClassicXref(c: Cursor): PdfDict? {
        while (true) {
            c.skipWhitespace()
            if (c.pos >= c.len) return null
            if (c.startsWith("trailer")) {
                c.pos += 7
                return readValue(c) as? PdfDict
            }
            val start = c.readToken().toIntOrNull() ?: return null
            val count = c.readToken().toIntOrNull() ?: return null
            if (count !in 0..(c.len - c.pos)) return null
            repeat(count) {
                val offsetText = c.readToken()
                c.readToken()
                val flag = c.readToken()
                if (flag.isEmpty()) return null
                val objectOffset = offsetText.toIntOrNull()
                if (flag == "n" && objectOffset != null && objectOffset > 0) {
                    val number = start + it
                    if (!xref.containsKey(number)) xref[number] = Entry(offset = objectOffset)
                }
            }
        }
    }

    private fun parseXrefStreamAt(offset: Int) {
        val stream = parseIndirectObjectAt(offset) as? PdfStream ?: return
        mergeTrailer(stream.dict)
        parseXrefStreamData(stream)
    }

    private fun parseXrefStreamData(stream: PdfStream) {
        val dict = stream.dict
        val widths = (resolve(dict["/W"]) as? PdfArray)?.items?.mapNotNull { numberInt(it) } ?: return
        if (widths.size < 3 || widths.sum() <= 0) return
        val data = decodeStream(stream) ?: return
        val size = numberInt(dict["/Size"]) ?: return
        val index = (resolve(dict["/Index"]) as? PdfArray)?.items?.mapNotNull { numberInt(it) } ?: listOf(0, size)
        val rowLength = widths.sum()
        var p = 0
        for (pair in index.chunked(2)) {
            if (pair.size < 2) break
            val start = pair[0]
            val count = pair[1]
            for (i in 0 until count) {
                if (p + rowLength > data.size) return
                var type = if (widths[0] == 0) 1 else 0
                var field2 = 0
                var field3 = 0
                var at = p
                for (w in 0 until 3) {
                    var v = 0
                    for (b in 0 until widths[w]) {
                        v = (v shl 8) or (data[at++].toInt() and 0xFF)
                    }
                    if (w == 0) {
                        if (widths[0] != 0) type = v
                    } else if (w == 1) {
                        field2 = v
                    } else {
                        field3 = v
                    }
                }
                p += rowLength
                val number = start + i
                if (xref.containsKey(number)) continue
                when (type) {
                    1 -> if (field2 > 0) xref[number] = Entry(offset = field2)
                    2 -> xref[number] = Entry(streamObj = field2, streamIndex = field3)
                }
            }
        }
    }

    private fun mergeTrailer(dict: PdfDict) {
        if (dict.containsKey("/Encrypt")) encrypted = true
        val current = trailer
        if (current == null) {
            trailer = dict
            return
        }
        val merged = HashMap(current.map)
        for ((key, value) in dict.map) if (!merged.containsKey(key)) merged[key] = value
        trailer = PdfDict(merged)
    }

    // ---- objects ----

    private fun resolve(value: PdfValue?): PdfValue {
        var current = value
        var guard = 0
        while (current is PdfRef && guard++ < 16) current = getObject(current.num)
        return current ?: PdfNull
    }

    private fun getObject(number: Int): PdfValue {
        cache[number]?.let { return it }
        val entry = xref[number] ?: return PdfNull
        if (!resolving.add(number)) return PdfNull
        try {
            val value = if (entry.streamObj >= 0) {
                loadObjectStream(entry.streamObj)[number] ?: PdfNull
            } else {
                parseIndirectObjectAt(entry.offset)
            }
            cache[number] = value
            return value
        } finally {
            resolving.remove(number)
        }
    }

    private fun parseIndirectObjectAt(offset: Int): PdfValue {
        if (offset !in 0 until data.size) return PdfNull
        val c = Cursor(data, offset)
        c.readToken().toIntOrNull() ?: return PdfNull
        c.readToken().toIntOrNull() ?: return PdfNull
        if (c.readToken() != "obj") return PdfNull
        val value = readValue(c) ?: return PdfNull
        c.skipWhitespace()
        if (value is PdfDict && c.startsWith("stream")) {
            c.pos += 6
            if (c.pos < c.len && data[c.pos] == '\r'.code.toByte()) c.pos++
            if (c.pos < c.len && data[c.pos] == '\n'.code.toByte()) c.pos++
            val start = c.pos
            var length = numberInt(resolve(value["/Length"]))
            if (length == null || length < 0) {
                val end = indexOf(data, "endstream", start)
                length = (if (end >= 0) end else data.size) - start
            }
            val safeLength = length.coerceIn(0, maxOf(0, data.size - start))
            return PdfStream(value, start, safeLength)
        }
        return value
    }

    private fun loadObjectStream(number: Int): Map<Int, PdfValue> {
        objectStreams[number]?.let { return it }
        val stream = getObject(number) as? PdfStream ?: return emptyMap()
        val bytes = decodeStream(stream) ?: return emptyMap()
        val count = numberInt(stream.dict["/N"]) ?: return emptyMap()
        val first = numberInt(stream.dict["/First"]) ?: return emptyMap()
        val objects = MemoryBytes(bytes)
        val header = Cursor(objects, 0)
        val pairs = ArrayList<Pair<Int, Int>>()
        repeat(count) {
            val objectNumber = header.readToken().toIntOrNull() ?: return emptyMap()
            val relative = header.readToken().toIntOrNull() ?: return emptyMap()
            pairs.add(objectNumber to relative)
        }
        val map = HashMap<Int, PdfValue>()
        pairs.forEachIndexed { index, (objectNumber, relative) ->
            val start = first + relative
            if (start !in 0 until bytes.size) return@forEachIndexed
            val end = pairs.getOrNull(index + 1)?.let { first + it.second } ?: bytes.size
            if (end <= start) return@forEachIndexed
            val c = Cursor(objects, start)
            val value = runCatching { readValue(c) }.getOrNull() ?: return@forEachIndexed
            map[objectNumber] = value
        }
        objectStreams[number] = map
        return map
    }

    // ---- values ----

    private fun readValue(c: Cursor): PdfValue? {
        c.skipWhitespace()
        if (c.pos >= c.len) return null
        return when (c.peek()) {
            0x2F -> readName(c)
            0x28 -> readLiteralString(c)
            0x5B -> readArray(c)
            0x3C -> if (c.pos + 1 < c.len && c.data[c.pos + 1] == 0x3C.toByte()) readDict(c) else readHexString(c)
            0x74 -> {
                if (c.startsWith("true")) {
                    c.pos += 4
                    PdfNull
                } else {
                    c.pos++
                    PdfNull
                }
            }
            0x66 -> {
                if (c.startsWith("false")) c.pos += 5 else c.pos++
                PdfNull
            }
            0x6E -> {
                if (c.startsWith("null")) c.pos += 4 else c.pos++
                PdfNull
            }
            else -> readNumberOrRef(c)
        }
    }

    private fun readName(c: Cursor): PdfName {
        c.pos++ // '/'
        val out = ByteArrayOutputStream()
        while (c.pos < c.len) {
            val b = c.data[c.pos].toInt() and 0xFF
            require(out.size() < 64 * 1024)
            if (b == 35 && c.pos + 2 < c.len) {
                val hi = hexValue(c.data[c.pos + 1].toInt() and 0xFF)
                val lo = hexValue(c.data[c.pos + 2].toInt() and 0xFF)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    c.pos += 3
                    continue
                }
            }
            if (b == 40 || b == 41 || b == 60 || b == 62 || b == 91 || b == 93 || b == 123 || b == 125 || b == 47 || b == 37 || b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32) break
            out.write(b)
            c.pos++
        }
        return PdfName(String(out.toByteArray(), Charsets.ISO_8859_1))
    }

    private fun readLiteralString(c: Cursor): PdfString {
        c.pos++ // '('
        val out = ByteArrayOutputStream()
        var depth = 1
        while (c.pos < c.len) {
            require(out.size() < 1024 * 1024)
            val b = c.data[c.pos].toInt() and 0xFF
            c.pos++
            when (b) {
                0x28 -> {
                    depth++
                    out.write(b)
                }
                0x29 -> {
                    depth--
                    if (depth == 0) return PdfString(out.toByteArray())
                    out.write(b)
                }
                0x5C -> {
                    if (c.pos >= c.len) break
                    val n = c.data[c.pos].toInt() and 0xFF
                    c.pos++
                    when (n) {
                        0x6E -> out.write('\n'.code)
                        0x72 -> out.write('\r'.code)
                        0x74 -> out.write('\t'.code)
                        0x62 -> out.write('\b'.code)
                        0x66 -> out.write(12)
                        0x28, 0x29, 0x5C -> out.write(n)
                        0x0D -> if (c.pos < c.len && c.data[c.pos] == 0x0A.toByte()) c.pos++
                        0x0A -> Unit
                        in 0x30..0x37 -> {
                            var value = n - 0x30
                            var digits = 1
                            while (digits < 3 && c.pos < c.len) {
                                val d = c.data[c.pos].toInt() and 0xFF
                                if (d !in 0x30..0x37) break
                                value = value * 8 + (d - 0x30)
                                c.pos++
                                digits++
                            }
                            out.write(value and 0xFF)
                        }
                        else -> out.write(n)
                    }
                }
                else -> out.write(b)
            }
        }
        return PdfString(out.toByteArray())
    }

    private fun readHexString(c: Cursor): PdfString {
        c.pos++ // '<'
        val out = ByteArrayOutputStream()
        var high = -1
        while (c.pos < c.len) {
            require(out.size() < 1024 * 1024)
            val b = c.data[c.pos].toInt() and 0xFF
            c.pos++
            if (b == 0x3E) break
            val v = hexValue(b)
            if (v < 0) continue
            if (high < 0) {
                high = v
            } else {
                out.write((high shl 4) or v)
                high = -1
            }
        }
        if (high >= 0) out.write(high shl 4)
        return PdfString(out.toByteArray())
    }

    private fun readArray(c: Cursor): PdfArray {
        c.pos++ // '['
        val items = ArrayList<PdfValue>()
        while (c.pos < c.len) {
            c.skipWhitespace()
            if (c.pos >= c.len) break
            if (c.peek() == 0x5D) {
                c.pos++
                break
            }
            val value = readValue(c) ?: break
            items.add(value)
        }
        return PdfArray(items)
    }

    private fun readDict(c: Cursor): PdfDict {
        c.pos += 2 // '<<'
        val map = HashMap<String, PdfValue>()
        while (c.pos < c.len) {
            c.skipWhitespace()
            if (c.pos >= c.len) break
            if (c.pos + 1 < c.len && c.data[c.pos] == 0x3E.toByte() && c.data[c.pos + 1] == 0x3E.toByte()) {
                c.pos += 2
                break
            }
            if (c.peek() != 0x2F) {
                c.pos++
                continue
            }
            val key = readName(c).value
            val value = readValue(c) ?: break
            map["/$key"] = value
        }
        return PdfDict(map)
    }

    private fun readNumberOrRef(c: Cursor): PdfValue {
        val start = c.pos
        while (c.pos < c.len) {
            val b = c.data[c.pos].toInt() and 0xFF
            val ok = (b in 0x30..0x39) || b == 0x2B || b == 0x2D || b == 0x2E
            if (!ok) break
            c.pos++
        }
        if (c.pos == start) {
            c.pos++
            return PdfNull
        }
        val token = c.data.text(start, c.pos)
        val number = token.toIntOrNull()
        if (number == null || token.contains('.')) return PdfNum(token)
        val afterFirst = c.pos
        c.skipWhitespace()
        var p = c.pos
        while (p < c.len && c.data[p].toInt() and 0xFF in 0x30..0x39) p++
        if (p > c.pos) {
            val second = c.data.text(c.pos, p).toIntOrNull()
            var q = p
            while (q < c.len && (c.data[q] == 32.toByte() || c.data[q] == 10.toByte() || c.data[q] == 13.toByte() || c.data[q] == 9.toByte())) q++
            if (second != null && q < c.len && c.data[q] == 'R'.code.toByte()) {
                val after = q + 1
                val delimiterAfter = after >= c.len || run {
                    val b = c.data[after].toInt() and 0xFF
                    b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32 || b == 40 || b == 41 || b == 60 || b == 62 || b == 91 || b == 93 || b == 123 || b == 125 || b == 47 || b == 37
                }
                if (delimiterAfter) {
                    c.pos = after
                    return PdfRef(number, second)
                }
            }
        }
        c.pos = afterFirst
        return PdfNum(token)
    }

    // ---- streams ----

    private fun decodeStream(stream: PdfStream): ByteArray? {
        val rawEnd = (stream.start + stream.length).coerceAtMost(data.size)
        if (stream.start !in 0 until rawEnd) return null
        if (stream.length > MAX_STREAM_BYTES) return null
        val raw = data.slice(stream.start, rawEnd)
        val filters = when (val f = resolve(stream.dict["/Filter"])) {
            is PdfName -> listOf(f.value)
            is PdfArray -> f.items.mapNotNull { (resolve(it) as? PdfName)?.value }
            else -> emptyList()
        }
        if (filters.isEmpty()) return raw
        var bytes = raw
        val parmsValue = resolve(stream.dict["/DecodeParms"])
        for ((index, filter) in filters.withIndex()) {
            if (filter != "FlateDecode" && filter != "Fl") return null
            bytes = inflate(bytes) ?: return null
            val parms = when (parmsValue) {
                is PdfDict -> if (filters.size == 1) parmsValue else null
                is PdfArray -> resolve(parmsValue.items.getOrNull(index)) as? PdfDict
                else -> null
            }
            if (parms != null) {
                val predictor = numberInt(parms["/Predictor"]) ?: 1
                if (predictor >= 10) {
                    val columns = numberInt(parms["/Columns"]) ?: 1
                    val colors = numberInt(parms["/Colors"]) ?: 1
                    val bits = numberInt(parms["/BitsPerComponent"]) ?: 8
                    bytes = unpredictPng(bytes, predictor, columns, colors, bits) ?: return null
                }
            }
        }
        return bytes
    }

    private fun inflate(raw: ByteArray): ByteArray? {
        val inflater = Inflater()
        inflater.setInput(raw)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buffer)
                } catch (_: DataFormatException) {
                    return null
                }
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_STREAM_BYTES) return null
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    private fun unpredictPng(input: ByteArray, predictor: Int, columns: Int, colors: Int, bits: Int): ByteArray? {
        val rowBytes = (columns * colors * bits + 7) / 8
        if (rowBytes <= 0) return null
        val bytesPerPixel = maxOf(1, (colors * bits + 7) / 8)
        val hasFilterByte = predictor >= 10
        val stride = rowBytes + (if (hasFilterByte) 1 else 0)
        if (input.isEmpty()) return input
        val rows = input.size / stride
        if (rows <= 0) return input
        val out = ByteArray(rows * rowBytes)
        var previous = ByteArray(rowBytes)
        for (row in 0 until rows) {
            val base = row * stride
            val filter = if (hasFilterByte) input[base].toInt() and 0xFF else predictor - 10
            val source = base + (if (hasFilterByte) 1 else 0)
            val current = ByteArray(rowBytes)
            val target = row * rowBytes
            for (i in 0 until rowBytes) {
                val raw = input[source + i].toInt() and 0xFF
                val left = if (i >= bytesPerPixel) current[i - bytesPerPixel].toInt() and 0xFF else 0
                val up = previous[i].toInt() and 0xFF
                val upLeft = if (i >= bytesPerPixel) previous[i - bytesPerPixel].toInt() and 0xFF else 0
                val value = when (filter) {
                    0 -> raw
                    1 -> raw + left
                    2 -> raw + up
                    3 -> raw + ((left + up) / 2)
                    4 -> raw + paeth(left, up, upLeft)
                    else -> raw
                }
                current[i] = value.toByte()
                out[target + i] = current[i]
            }
            previous = current
        }
        return out
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    // ---- document parts ----

    private fun readInfo(): PdfDocumentInfo {
        val info = resolve(trailer?.get("/Info")) as? PdfDict ?: return PdfDocumentInfo()
        return PdfDocumentInfo(title = textOf(info["/Title"]), author = textOf(info["/Author"]))
    }

    private fun textOf(value: PdfValue?): String? {
        val string = resolve(value) as? PdfString ?: return null
        val text = decodeTextString(string.bytes)
            .replace(Regex("\\s+"), " ")
            .trim()
        return text.takeIf { it.isNotEmpty() }
    }

    private fun collectPages(node: PdfValue?) {
        val visited = HashSet<Int>()
        fun walk(value: PdfValue?, depth: Int) {
            if (value == null || depth > 64) return
            val reference = value as? PdfRef
            if (reference != null && !visited.add(reference.num)) return
            val dict = resolve(value) as? PdfDict ?: return
            val type = (resolve(dict["/Type"]) as? PdfName)?.value
            val kids = resolve(dict["/Kids"]) as? PdfArray
            if (type == "Pages" || (type == null && kids != null)) {
                kids?.items?.forEach { walk(it, depth + 1) }
            } else {
                if (reference != null) pageIndexByObject[reference.num] = pageCount
                pageCount++
            }
        }
        walk(node, 0)
    }

    private fun readOutline(): List<PdfOutlineEntry> {
        val catalog = catalog ?: return emptyList()
        val outlines = resolve(catalog["/Outlines"]) as? PdfDict ?: return emptyList()
        val result = ArrayList<PdfOutlineEntry>()
        val visited = HashSet<Int>()

        fun visit(first: PdfValue?, depth: Int) {
            var current: PdfValue? = first
            var guard = 0
            while (current != null && guard++ < 10_000 && result.size < MAX_OUTLINE_ENTRIES) {
                val reference = current as? PdfRef
                if (reference != null && !visited.add(reference.num)) return
                val item = resolve(current) as? PdfDict ?: return
                val title = textOf(item["/Title"]).orEmpty()
                val destination = if (item["/Dest"] != null) item["/Dest"] else goToDestination(item["/A"])
                if (title.isNotEmpty()) {
                    result.add(PdfOutlineEntry(title, pageIndexForDestination(destination), depth))
                }
                if (depth < 8 && item["/First"] != null) visit(item["/First"], depth + 1)
                current = item["/Next"]
            }
        }
        visit(outlines["/First"], 1)
        return result
    }

    private fun goToDestination(action: PdfValue?): PdfValue? {
        val dict = resolve(action) as? PdfDict ?: return null
        val kind = (resolve(dict["/S"]) as? PdfName)?.value
        if (kind != "GoTo") return null
        return dict["/D"]
    }

    private fun pageIndexForDestination(destination: PdfValue?, depth: Int = 0): Int {
        if (destination == null || depth > 4) return -1
        return when (val value = resolve(destination)) {
            is PdfArray -> {
                // The first entry is a page reference (dereferencing it would
                // produce the page dictionary, not the id the map is keyed by).
                when (val first = value.items.firstOrNull()) {
                    is PdfRef -> pageIndexByObject[first.num] ?: -1
                    is PdfNum -> first.int?.takeIf { it in 0 until pageCount } ?: -1
                    else -> -1
                }
            }
            is PdfName -> pageIndexForDestination(lookupNamedDestination(value.value), depth + 1)
            is PdfString -> pageIndexForDestination(lookupNamedDestination(decodeTextString(value.bytes)), depth + 1)
            is PdfDict -> pageIndexForDestination(value["/D"] ?: value["/Dest"], depth + 1)
            is PdfNum -> value.int?.takeIf { it in 0 until pageCount } ?: -1
            else -> -1
        }
    }

    private fun lookupNamedDestination(name: String): PdfValue? {
        val catalog = catalog ?: return null
        val namesDictionary = resolve(catalog["/Names"]) as? PdfDict
        namesDictionary?.get("/Dests")?.let { tree ->
            lookupNameTree(tree, name, 0)?.let { return it }
        }
        val oldStyle = resolve(catalog["/Dests"]) as? PdfDict
        return oldStyle?.get("/$name")
    }

    private fun lookupNameTree(node: PdfValue?, name: String, depth: Int): PdfValue? {
        if (node == null || depth > 32) return null
        val dict = resolve(node) as? PdfDict ?: return null
        val names = resolve(dict["/Names"]) as? PdfArray
        if (names != null) {
            var i = 0
            while (i + 1 < names.items.size) {
                val key = when (val k = resolve(names.items[i])) {
                    is PdfString -> decodeTextString(k.bytes)
                    is PdfName -> k.value
                    else -> null
                }
                if (key == name) return names.items[i + 1]
                i += 2
            }
        }
        val kids = resolve(dict["/Kids"]) as? PdfArray
        if (kids != null) {
            for (kid in kids.items) {
                lookupNameTree(kid, name, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun numberInt(value: PdfValue?): Int? {
        val number = resolve(value) as? PdfNum ?: return null
        return number.int ?: number.text.toDoubleOrNull()?.toInt()
    }

    private fun hexValue(b: Int): Int = when (b) {
        in 0x30..0x39 -> b - 0x30
        in 0x41..0x46 -> b - 0x41 + 10
        in 0x61..0x66 -> b - 0x61 + 10
        else -> -1
    }

    private fun indexOf(source: PdfBytes, word: String, from: Int): Int {
        val target = word.toByteArray(Charsets.ISO_8859_1)
        var i = maxOf(0, from)
        outer@ while (i <= source.size - target.size) {
            for (j in target.indices) if (source[i + j] != target[j]) {
                i++
                continue@outer
            }
            return i
        }
        return -1
    }
}

// ---- text strings ----

/** Decodes a PDF text string: UTF-16 with a BOM, otherwise PDFDocEncoding. */
internal fun decodeTextString(bytes: ByteArray): String {
    if (bytes.size >= 2) {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    val out = StringBuilder(bytes.size)
    for (raw in bytes) {
        val b = raw.toInt() and 0xFF
        out.append(PDF_DOC_ENCODING[b])
    }
    return out.toString()
}

private val PDF_DOC_ENCODING: CharArray = CharArray(256) { i ->
    when (i) {
        0x18 -> '\u02D8'
        0x19 -> '\u02C7'
        0x1A -> '\u02C6'
        0x1B -> '\u02D9'
        0x1C -> '\u02DD'
        0x1D -> '\u02DB'
        0x1E -> '\u02DA'
        0x1F -> '\u02DC'
        0x80 -> '\u2022'
        0x81 -> '\u2020'
        0x82 -> '\u2021'
        0x83 -> '\u2026'
        0x84 -> '\u2014'
        0x85 -> '\u2013'
        0x86 -> '\u0192'
        0x87 -> '\u2044'
        0x88 -> '\u2039'
        0x89 -> '\u203A'
        0x8A -> '\u2212'
        0x8B -> '\u2030'
        0x8C -> '\u201E'
        0x8D -> '\u201C'
        0x8E -> '\u201D'
        0x8F -> '\u2018'
        0x90 -> '\u2019'
        0x91 -> '\u201A'
        0x92 -> '\u2122'
        0x93 -> '\uFB01'
        0x94 -> '\uFB02'
        0x95 -> '\u0141'
        0x96 -> '\u0152'
        0x97 -> '\u0160'
        0x98 -> '\u0178'
        0x99 -> '\u017D'
        0x9A -> '\u0131'
        0x9B -> '\u0142'
        0x9C -> '\u0153'
        0x9D -> '\u0161'
        0x9E -> '\u017E'
        0xA0 -> '\u20AC'
        else -> i.toChar()
    }
}

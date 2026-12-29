package app.yume.android.data

import java.io.InputStream
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Base64
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Bounded Yume v1 subset. No object deserialization, external references or file access. */
internal object Plist {
    const val LIMIT = 16 * 1024 * 1024
    private const val NODES = 50_000

    fun read(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32768)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            require(n > 0 && out.size() + n <= LIMIT) { "Размер копии превышает 16 МБ" }
            out.write(buffer, 0, n)
        }
    }

    fun parse(data: ByteArray): Map<*, *> {
        require(data.size in 1..LIMIT)
        if (data.take(8).toByteArray().decodeToString() == "bplist00") return Binary(data).root()
        val xml = data.decodeToString(throwOnInvalidSequence = true)
        require("<!ENTITY" !in xml && "<![" !in xml)
        val handler = Xml()
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(xml.reader()), handler)
        return handler.root as Map<*, *>
    }

    private class Xml : DefaultHandler() {
        class Node(val name: String) {
            val text = StringBuilder()
            val children = ArrayList<Any>()
        }
        class Key(val value: String)
        private val stack = mutableListOf<Node>()
        private var count = 0
        var root: Any? = null

        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader())

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
            require(++count <= NODES && stack.size < 24)
            require((qName == "plist") == stack.isEmpty())
            stack.add(Node(qName))
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            stack.lastOrNull()?.text?.append(ch, start, length)
        }
        override fun endElement(uri: String?, localName: String?, qName: String) {
            val node = stack.removeAt(stack.lastIndex)
            val t = node.text.toString()
            val children = node.children
            if (qName in listOf("plist", "array", "dict")) require(t.isBlank()) else require(children.isEmpty())
            val value: Any = when (qName) {
                "plist" -> children.single()
                "dict" -> linkedMapOf<String, Any>().apply {
                    require(children.size % 2 == 0)
                    for (i in children.indices step 2) {
                        require(children[i + 1] !is Key)
                        require(put((children[i] as Key).value, children[i + 1]) == null)
                    }
                }
                "array" -> children.also { require(it.none { entry -> entry is Key }) }
                "key" -> Key(t)
                "string" -> t
                "date" -> Instant.parse(t.trim())
                "integer" -> t.trim().toLong()
                "real" -> t.trim().toDouble().also { require(it.isFinite()) }
                "data" -> Base64.getDecoder().decode(t.filterNot { it.isWhitespace() })
                "true", "false" -> (qName == "true").also { require(t.isBlank()) }
                else -> error("Неизвестный тип plist")
            }
            if (stack.isEmpty()) root = value else stack.last().children.add(value)
        }
    }

    private class Binary(val bytes: ByteArray) {
        private val trailer = bytes.size - 32
        private fun number(pos: Int, size: Int): Long {
            require(size in 1..8 && pos in 0..bytes.size - size)
            var n = 0L
            repeat(size) { n = (n shl 8) or (bytes[pos + it].toLong() and 255) }
            return n
        }
        private fun index(pos: Int, size: Int) = number(pos, size).also { require(it in 0L..LIMIT.toLong()) }.toInt()
        private val width = index(trailer + 6, 1)
        private val ref = index(trailer + 7, 1)
        private val count = index(trailer + 8, 8)
        private val table = index(trailer + 24, 8)
        private var visits = 0
        private var decoded = 0L

        fun root(): Map<*, *> {
            require(width in 1..8 && ref in 1..8 && count in 1..NODES && table + count * width == trailer)
            return value(index(trailer + 16, 8), 0) as Map<*, *>
        }
        private fun value(id: Int, depth: Int): Any {
            require(id in 0 until count && depth < 24 && ++visits <= NODES)
            var p = index(table + id * width, width)
            require(p in 8 until table)
            val tag = index(p++, 1)
            val kind = tag shr 4
            var n = tag and 15
            fun take(size: Int): Int {
                require(size in 0..table - p)
                decoded += size
                require(decoded <= LIMIT * 2L)
                return p.also { p += size }
            }
            if (kind >= 4 && n == 15) {
                val marker = index(take(1), 1)
                require(marker in 16..19)
                val length = 1 shl (marker and 15)
                n = index(take(length), length)
            }
            fun child(start: Int, i: Int) = value(index(start + i * ref, ref), depth + 1)
            return when (kind) {
                0 -> (n == 9).also { require(n == 8 || n == 9) }
                1 -> number(take(1 shl n), 1 shl n)
                2 -> when (n) {
                    2 -> Float.fromBits(number(take(4), 4).toInt()).toDouble()
                    3 -> Double.fromBits(number(take(8), 8))
                    else -> error("real")
                }.also { require(it.isFinite()) }
                3 -> {
                    require(n == 3)
                    val seconds = Double.fromBits(number(take(8), 8))
                    require(seconds.isFinite())
                    Instant.ofEpochSecond(978307200).plusMillis((seconds * 1000).toLong())
                }
                4 -> bytes.copyOfRange(take(n), p)
                5, 6 -> {
                    val size = if (kind == 5) n else n * 2
                    val charset = if (kind == 5) Charsets.US_ASCII else Charsets.UTF_16BE
                    charset.newDecoder().decode(ByteBuffer.wrap(bytes, take(size), size)).toString()
                }
                10, 13 -> {
                    require(n <= NODES)
                    val start = take(n * ref * if (kind == 10) 1 else 2)
                    if (kind == 10) List(n) { child(start, it) }
                    else linkedMapOf<String, Any>().apply {
                        repeat(n) { require(put(child(start, it) as String, child(start, n + it)) == null) }
                    }
                }
                else -> error("Неизвестный тип plist")
            }
        }
    }
}

package app.yume.android.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.File
import java.nio.ByteBuffer

internal const val TEXT_LIMIT = 2L * 1024 * 1024
internal const val MAX_BLOCKS = 25000
internal val textKinds = setOf("TXT","HTML","HTM","XHTML")

/** Reads only the supplied bytes. No WebView, URL resolution, XML entity resolver or image blocks. */
internal object LocalText {
    fun read(file: File, kind: String): List<Block> {
        require(file.length() in 1..TEXT_LIMIT && kind in textKinds)
        return parse(file.readBytes(),kind)
    }

    fun parse(bytes: ByteArray, kind: String): List<Block> {
        require(bytes.size.toLong() in 1..TEXT_LIMIT && kind in textKinds)
        val utf16=bytes.size>=2 && ((bytes[0].toInt()==-1 && bytes[1].toInt()==-2) ||
            (bytes[0].toInt()==-2 && bytes[1].toInt()==-1))
        val charset=if (utf16) Charsets.UTF_16 else Charsets.UTF_8
        val text=charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        require(text.none { it<' ' && it !in "\r\n\t\u000c" })
        val plain=if (kind=="TXT") text else html(text)
        val result=ArrayList<Block>()
        for (line in plain.lineSequence()) {
            if (line.isBlank()) continue
            var start=0
            while (start<line.length) {
                require(result.size<MAX_BLOCKS)
                var end=minOf(start+4096,line.length)
                if (end<line.length && line[end-1].isHighSurrogate()) end--
                result.add(Block.Para(listOf(Run(line.substring(start,end)))))
                start=end
            }
        }
        require(result.isNotEmpty())
        return result
    }

    private fun html(text: String): String {
        require(text.length<=1_048_576 && text.count { it=='<' }<=30000)
        require(!text.contains("<!ENTITY",ignoreCase=true))
        val root=Jsoup.parse(text).body()
        val skip=setOf("script","style","iframe","frame","object","embed","svg","math","template",
            "noscript","audio","video","canvas","form","button","textarea","select","head","title")
        val out=StringBuilder()
        var excluded=-1
        var pre=0
        fun boundary() { if (out.isNotEmpty() && out.last()!='\n') out.append('\n') }
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                require(depth<=128)
                if (excluded>=0) return
                when (node) {
                    is Element -> {
                        val tag=node.normalName().substringAfterLast(':')
                        if (tag in skip || node.hasAttr("hidden")) { excluded=depth; return }
                        if (node.isBlock || tag=="br" || tag=="td" || tag=="th") boundary()
                        if (tag=="pre") pre++
                    }
                    is TextNode -> out.append(if (pre>0) node.wholeText else node.text())
                }
            }
            override fun tail(node: Node, depth: Int) {
                if (excluded>=0) {
                    if (depth==excluded) excluded=-1
                    return
                }
                if (node is Element) {
                    if (node.normalName()=="pre") pre--
                    if (node.isBlock) boundary()
                }
            }
        },root)
        return out.toString()
    }
}

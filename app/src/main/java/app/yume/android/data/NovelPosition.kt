package app.yume.android.data

import org.json.JSONObject

internal fun Block.sourceText(): String = when (this) {
    is Block.Para -> runs.joinToString("") { it.text }
    is Block.Heading -> text
    is Block.Quote -> text
    is Block.Rule -> "* * *"
    is Block.Image -> ""
}

// UTF-16 offsets match StaticLayout and Compose TextLayoutResult.
internal data class NovelPosition(val block: Int, val offset: Int = 0, val fraction: Float = 0f) {
    init { require(block >= 0 && offset >= 0 && fraction in 0f..1f) }

    fun validFor(blocks: List<Block>): NovelPosition? {
        val b = blocks.getOrNull(block) ?: return null
        if (b is Block.Image) return copy(offset = 0)
        val text = b.sourceText()
        var at = offset.coerceAtMost((text.length - 1).coerceAtLeast(0))
        if (at > 0 && text[at].isLowSurrogate() && text[at-1].isHighSurrogate()) at--
        return NovelPosition(block, at)
    }

    fun save(session: Session, title: Int, chapter: Int) {
        session.checkCurrent()
        if (!session.site.isRanobe || session.owner == "pending" || title <= 0 || chapter <= 0) return
        KV.putString(key(session, title, chapter), JSONObject().put("block", block)
            .put("offset", offset).put("fraction", fraction).toString())
    }

    companion object {
        private fun key(s: Session, title: Int, chapter: Int) =
            "reader.v1.novel." + s.site.key + "." + title + "." + chapter

        fun load(session: Session, title: Int, chapter: Int): NovelPosition? {
            session.checkCurrent()
            if (!session.site.isRanobe || session.owner == "pending") return null
            val raw = KV.getString(key(session, title, chapter), null) ?: return null
            return runCatching {
                val o = JSONObject(raw)
                NovelPosition(o.getInt("block"), o.getInt("offset"), o.getDouble("fraction").toFloat())
            }.getOrNull()
        }
    }
}

package app.yume.android.data

import org.json.JSONArray
import org.json.JSONObject

internal class WrongReplyBranch : Exception("Сайт не указал ветку ответов")

internal data class Discussion(
    val session: Session,
    val postId: Int,
    val type: String,
    val postPage: Int? = null,
) {
    init {
        require(postId > 0)
        require(postPage == null || (session.site.isManga && type == "chapter" && postPage > 0))
        require(type == session.site.postType || type == if (session.site.isAnime) "episode" else "chapter")
    }

    val types: List<String> get() = when (type) {
        "episode" -> listOf("episode", "episodes", "anime_episode", "animeEpisode", "anime-episode", "video")
        "chapter" -> listOf("chapter", "chapters", if (session.site.isRanobe) "ranobe_chapter" else "manga_chapter", "book_chapter")
        else -> listOf(type)
    }

    fun query(batch: Int, alias: String, parent: Int?, parentKey: String): List<Pair<String, String>> = buildList {
        require(batch > 0 && alias in types)
        add("post_id" to postId.toString())
        add("post_type" to alias)
        add("page" to batch.toString())
        postPage?.let {
            add("post_page" to it.toString())
            add("sort_by" to "id")
            add("sort_type" to "desc")
        }
        parent?.let { add(parentKey to it.toString()) }
    }

    fun body(text: String, parent: Int?) = JSONObject().put("comment", text)
        .put("post_id", postId).put("post_type", type).apply {
            postPage?.let { put("post_page", it) }
            parent?.let { put("parent_comment", it) }
        }

    fun document(text: String, parent: Int?, root: Int?, level: Int): JSONObject {
        val paragraphs = JSONArray()
        for (line in text.lines()) {
            val p = JSONObject().put("type", "paragraph")
            if (line.isNotEmpty()) p.put("content", JSONArray().put(JSONObject().put("type", "text").put("text", line)))
            paragraphs.put(p)
        }
        return body(text, parent)
            .put("comment", JSONObject().put("type", "doc").put("content", paragraphs))
            .put("parent_comment", parent ?: JSONObject.NULL)
            .put("root_id", root ?: JSONObject.NULL)
            .put("comment_level", level)
            .put("attachments", JSONArray())
    }

    private fun checkScope(row: JSONObject) {
        require(Discovery.accepts(session.site, row)) { "Неверный источник обсуждения" }
        if (!row.isNull("post_id")) require(J.int(row.opt("post_id")) == postId)
        if (!row.isNull("post_type")) require(J.str(row.opt("post_type")) in types)
        if (postPage != null && (!row.isNull("post_page") || !row.isNull("chapter_page"))) {
            require((J.int(row.opt("post_page")) ?: J.int(row.opt("chapter_page"))) == postPage) { "Сайт не разделил обсуждения по страницам" }
        }
    }

    fun parse(root: Any?, batch: Int, parent: Int?): Api.CommentsPage {
        val envelope = root as? JSONObject
        if (envelope != null) {
            checkScope(envelope)
            require(!envelope.has("error") && envelope.optBoolean("success", true))
        }
        val data = envelope?.opt("data") ?: envelope?.opt("comments") ?: root
        require(data is JSONArray || data is JSONObject)
        val meta = envelope?.optJSONObject("meta") ?: (data as? JSONObject)?.optJSONObject("meta")
        if (meta?.has("current_page") == true) require(meta.getInt("current_page") == batch)
        val more = when {
            meta?.has("has_next_page") == true -> meta.getBoolean("has_next_page")
            meta?.has("last_page") == true -> meta.getInt("last_page") > batch
            else -> null
        }
        val results = linkedMapOf<Int, CommentItem>()
        fun collect(v: Any?, inherited: Int?, depth: Int) {
            require(depth <= 24) { "Слишком глубокая ветка" }
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) collect(v.get(i), inherited, depth + 1)
                is JSONObject -> {
                    val id = J.int(v.opt("id"))
                    if (id != null && listOf("comment","content","text","body").any { v.has(it) }) {
                        require(id > 0)
                        checkScope(v)
                        val p = listOf("parent_comment", "parent_id", "parent_comment_id")
                            .firstNotNullOfOrNull { J.int(v.opt(it))?.takeIf { n -> n > 0 } } ?: inherited
                        val row = requireNotNull(CommentItem.from(v)).copy(parent = p?.takeUnless { it == id })
                        results.putIfAbsent(id, row)
                        for (k in listOf("children","comments","replies")) {
                            if (v.opt(k) is JSONArray || v.opt(k) is JSONObject) collect(v.get(k), id, depth + 1)
                        }
                    } else {
                        val keys = v.keys().asSequence().filter { k ->
                            k !in setOf("meta","links","user","votes","pagination") &&
                                (v.opt(k) is JSONArray || v.opt(k) is JSONObject)
                        }.toList()
                        require(keys.isNotEmpty() || (v.length() == 0 && data !== root))
                        for (k in keys) collect(v.get(k), inherited, depth + 1)
                    }
                }
                else -> error("Некорректный список комментариев")
            }
        }
        collect(data, null, 0)
        val items = if (parent == null) results.values.toList() else {
            val descendants = mutableSetOf(parent)
            for (depth in 1..24) {
                val before = descendants.size
                for ((id, row) in results) if (row.parent in descendants) descendants.add(id)
                if (descendants.size == before) break
            }
            val matching = results.values.filter { it.id != parent && it.id in descendants }
            if (matching.isEmpty() && results.isNotEmpty()) {
                if (results.size != 1 || parent !in results) throw WrongReplyBranch()
            }
            matching
        }
        return Api.CommentsPage(items, more)
    }
}

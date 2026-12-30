package app.yume.android.data

import java.time.Instant
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal object BackupFormat {
    val media = setOf("profile.header", "profile.avatar")
    private val arrays = Regex("""(favorites|history)(\.(manga|novels|hentai))?\.v1|(?:bookmarks|highlights|friends\.local)\.v1""")
    private val objects = setOf("read.v1", "readlast.v1", "progress.v1", "activity.v1", "favmeta.v1",
        "fav.names.v1") + setOf("anime","manga","ranobe","hentai").map { "profile.folderStyles.$it" }
    private val title = Regex("""manga\.(tprefs|mode)\.(manga|hentai)\.[0-9]+""")
    private val bools = setOf("set.keepAwake", "set.android.reduceMotion", "set.resume", "set.autoNext",
        "set.kodikDirect", "off.wifi", "off.prefetch", "set.haptics", "set.glass", "manga.autobg",
        "manga.auto.next", "manga.f.gray", "manga.tapzones", "profile.header.on", "profile.avatar.on",
        "reader.serif", "reader.bold", "reader.justify", "reader.indent")
    private val numbers = setOf("manga.auto.speed", "manga.f.dim", "manga.f.warm", "reader.font",
        "reader.lh", "reader.margin", "reader.dim", "reader.warm")
    private val strings = setOf("set.platform", "set.theme", "manga.mode.default", "manga.anim",
        "novel.mode", "novel.anim", "off.limitGB", "off.overflow", "reader.theme", "fav.sort")
    private val historyKeys = setOf("search.history", "catalog.recent.public", "catalog.recent.private")
    private val annotation = Regex("""search\.annotation\.(anime|manga|ranobe|hentai)\.[0-9]+""")
    private val shelves = setOf(Site.ANIME, Site.MANGA, Site.RANOBE).map { Shelves.key(it) }
    private val reader = Regex("""reader\.v1\.manga\.[0-9]+\.[0-9]+""")
    private fun json(k: String) = reader.matches(k) || k in shelves || annotation.matches(k) || k in media || k in objects || arrays.matches(k) ||
        (title.matches(k) && k.startsWith("manga.tprefs."))
    private fun supported(k: String) = json(k) || k in numbers || k in strings || k in bools ||
        k in historyKeys || title.matches(k) || k.matches(Regex("""accent\.android\.(manga|anime|ranobe|hentai)"""))

    data class Plan(val values: Map<String, Any>, val files: Map<String, ByteArray>,
                    val skipped: List<String>, val owner: String?, val date: Instant?)

    fun safeName(s: String) = s.isNotBlank() && s.toByteArray().size <= 255 && !s.startsWith(".") &&
        s.none { it.isISOControl() || it == '/' || it == '\\' }

    private fun validate(k: String, text: String) {
        // Bound nesting before the recursive platform JSON parser sees external input.
        var quoted = false
        var escaped = false
        var depth = 0
        for (c in text.trim()) {
            when {
                escaped -> escaped = false
                quoted && c == '\\' -> escaped = true
                c == '"' -> quoted = !quoted
                !quoted && (c == '[' || c == '{') -> require(++depth <= 32)
                !quoted && (c == ']' || c == '}') -> require(--depth >= 0)
                !quoted && depth == 0 -> require(c.isWhitespace())
            }
        }
        require(depth == 0 && !quoted)
        val parser = org.json.JSONTokener(text)
        val root = parser.nextValue()
        require(parser.nextClean() == 0.toChar())
        if (arrays.matches(k)) {
            val a = root as JSONArray
            val ids = mutableSetOf<Int>()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (k.startsWith("favorites") || k.startsWith("history")) {
                    val title = if (k.startsWith("history")) o.getJSONObject("anime") else o
                    val id = title.get("id") as Int
                    require(id > 0 && ids.add(id))
                }
                requireNotNull(when {
                    k.startsWith("favorites") -> Title.fromJson(o)
                    k.startsWith("history") -> HistoryItem.from(o)
                    k.startsWith("friends") -> Friend.fromJson(o)
                    k.startsWith("bookmarks") -> Bookmark.from(o)
                    else -> Highlight.from(o)
                })
            }
            return
        }
        val o = root as JSONObject
        when {
            reader.matches(k) -> {
                PageAnchor.parse(o)
                if (o.has("seen")) {
                    val seen = o.getJSONArray("seen")
                    for (i in 0 until seen.length()) require(seen.get(i) is String)
                }
            }
            k in shelves -> Shelves.decode(o)
            annotation.matches(k) -> {
                val title = requireNotNull(Title.fromJson(o.getJSONObject("title")))
                require(title.id == k.substringAfterLast('.').toInt() && o.get("text") is String)
            }
            k in media -> {
                require(safeName(o.get("file") as String))
                require(o.get("kind") in setOf("image", "gif", "video"))
                for (key in listOf("aspect", "scale", "x", "y")) {
                    val v = (o.get(key) as Number).toDouble()
                    require(v.isFinite() && (key != "aspect" || v > 0) && (key != "scale" || v in 1.0..6.0))
                }
            }
            title.matches(k) -> {
                for (name in listOf("enabled", "autoBG", "autoNext", "gray")) require(o.get(name) is Boolean)
                require(o.get("anim") is String)
                for (name in listOf("speed", "dim", "warm")) require(o.get(name) is Number)
            }
            else -> for (id in o.keys()) when (k) {
                "read.v1" -> {
                    id.toInt()
                    val a = o.getJSONArray(id)
                    for (i in 0 until a.length()) require(a.get(i) is Int)
                }
                "readlast.v1" -> { id.toInt(); require(o.get(id) is Int) }
                "progress.v1" -> {
                    id.toInt()
                    val item = o.getJSONObject(id)
                    for (name in listOf("position", "duration", "updated")) require(item.get(name) is Number)
                }
                "fav.names.v1" -> require(o.get(id) is String)
                else -> require(o.get(id) is JSONObject)
            }
        }
    }

    fun inspect(bytes: ByteArray, target: String): Plan {
        val root = Plist.parse(bytes)
        require(root["app"] == "Yume" && root["version"] == 1L) { "Нужна копия Yume версии 1" }
        val owner = root["owner"] as String?
        require(owner == null || owner == target) { "Копия другого аккаунта" }
        val values = linkedMapOf<String, Any>()
        val skipped = mutableListOf<String>()
        for (field in root.keys) if (field !in setOf("app","version","owner","date","defaults","files")) skipped.add(field as String)
        val files = linkedMapOf<String, ByteArray>()
        for ((name, bytesValue) in (root["files"] as Map<*, *>?).orEmpty()) {
            require(name is String && safeName(name) && bytesValue is ByteArray && bytesValue.isNotEmpty())
            files[name] = bytesValue
        }
        for ((key, v) in root["defaults"] as Map<*, *>) {
            require(key is String && key.length in 1..255 && key.none { it.isISOControl() })
            if (!supported(key)) { skipped.add(key); continue }
            values[key] = when {
                key in bools -> v as Boolean
                key in numbers -> (v as Number).toFloat().also {
                    require(it.isFinite() && it in 0f..1000f)
                    if (key == "reader.font") require(it in 8f..100f)
                }
                key in historyKeys -> {
                    require(v is List<*> && v.all { it is String })
                    JSONArray(v).toString()
                }
                json(key) -> {
                    val s = if (v is ByteArray) v.decodeToString(throwOnInvalidSequence = true) else v as String
                    validate(key, s)
                    s
                }
                key == "off.limitGB" -> v.toString().also { require(it.toInt() >= 0) }
                key == "set.platform" -> (v as String).also { require(it in setOf("anime","ranobe","manga","hentai")) }
                else -> v as String
            }
        }
        val used = mutableSetOf<String>()
        for (key in media) {
            val name = (values[key] as String?)?.let { JSONObject(it).getString("file") }
            if (name != null && files.containsKey(name)) {
                val mediaBytes = files.getValue(name)
                val kind = JSONObject(values.getValue(key) as String).getString("kind")
                if (kind == "gif") require(mediaBytes.take(6).toByteArray().decodeToString() in setOf("GIF87a", "GIF89a"))
                used.add(name)
            }
            else {
                if (values.remove(key) != null) skipped.add(key)
                if (values.remove("$key.on") != null) skipped.add("$key.on")
            }
        }
        skipped.addAll(files.keys - used)
        return Plan(values, files.filterKeys { it in used }, skipped, owner, root["date"] as Instant?)
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun data(bytes: ByteArray) = "<data>" + Base64.getEncoder().encodeToString(bytes) + "</data>"

    // Compare only our own canonical export, ignoring the generated timestamp.
    fun sameSnapshot(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        val tag = "<date>"
        val start = b.decodeToString(0, minOf(b.size, 512)).indexOf(tag)
        if (start < 0) return false
        val stamp = start + tag.length
        return a.indices.all { i -> (i in stamp until stamp + 20) || a[i] == b[i] }
    }

    fun encode(owner: String, all: Map<String, *>, read: (String) -> ByteArray): ByteArray {
        val files = mutableSetOf<String>()
        val xml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>""")
            append("<key>app</key><string>Yume</string><key>version</key><integer>1</integer>")
            append("<key>owner</key><string>${escape(owner)}</string><key>date</key><date>${Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)}</date>")
            append("<key>defaults</key><dict>")
            for ((k, v) in all.toSortedMap()) {
                if (!supported(k)) continue
                if (k in media) files.add(JSONObject(v as String).getString("file").also { require(safeName(it)) })
                append("<key>${escape(k)}</key>")
                when {
                    k in historyKeys -> {
                        val a = JSONArray(v as String)
                        append("<array>")
                        for (i in 0 until a.length()) append("<string>${escape(a.getString(i))}</string>")
                        append("</array>")
                    }
                    json(k) -> append(data((v as String).toByteArray()))
                    v is Boolean -> append(if (v) "<true/>" else "<false/>")
                    v is Float -> append("<real>$v</real>")
                    else -> append("<string>${escape(v as String)}</string>")
                }
                require(length <= Plist.LIMIT)
            }
            append("</dict><key>files</key><dict>")
            for (name in files) {
                val bytes = read(name)
                require(length + bytes.size * 4L / 3 <= Plist.LIMIT)
                append("<key>${escape(name)}</key>")
                append(data(bytes))
            }
            append("</dict></dict></plist>")
        }
        return xml.toByteArray().also { require(it.size <= Plist.LIMIT) }
    }
}

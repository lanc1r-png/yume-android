package app.yume.android

/** No device state here. The preview and main app share these decisions. */
internal object ShellPolicy {
    fun accentKey(site: String) = "accent.android.$site"

    fun accent(site: String, read: (String) -> String?): String {
        for (key in listOf(accentKey(site), "android.accent")) {
            val value = read(key) ?: continue
            if (value == "dynamic" || value.matches(Regex("[A-Fa-f0-9]{6}"))) return value
        }
        return when (site) {
            "anime" -> "4169DF"
            "manga" -> "C34457"
            "ranobe" -> "B25D17"
            else -> "9052CB"
        }
    }

    fun matches(query: String, text: String): Boolean {
        fun normalize(s: String) = s.lowercase().replace('ё', 'е').trim()
        val words = normalize(text)
        return normalize(query).split(Regex("\\s+")).all { it in words }
    }

    /** Never substitute the next available part for a missing ID. */
    fun position(ids: List<Int>, target: Int) = ids.indexOf(target).takeIf { it >= 0 }

    /** The reader's next/previous buttons cannot jump across holes in a download. */
    fun contiguous(ids: List<Int>, saved: Set<Int>, target: Int): IntRange? {
        val index = position(ids, target) ?: return null
        if (target !in saved) return null
        var first = index
        var last = index
        while (first > 0 && ids[first - 1] in saved) first--
        while (last < ids.lastIndex && ids[last + 1] in saved) last++
        return first..last
    }
}

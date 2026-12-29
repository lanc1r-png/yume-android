package app.yume.android

import org.junit.Assert.*
import org.junit.Test

class ShellPolicyTest {
    @Test fun oldSettingsSurvivePerSourceEdits() {
        val prefs = mutableMapOf("android.accent" to "BA8ACD", "history.v1" to "untouched")
        prefs[ShellPolicy.accentKey("manga")] = "dynamic"
        assertEquals("dynamic", ShellPolicy.accent("manga", prefs::get))
        assertEquals("BA8ACD", ShellPolicy.accent("anime", prefs::get))
        assertEquals("untouched", prefs["history.v1"])
    }

    @Test fun invalidAccentFallsBack() {
        assertEquals(4, listOf("manga", "anime", "ranobe", "hentai").map {
            ShellPolicy.accent(it) { "oops" }
        }.distinct().size)
    }

    @Test fun searchIgnoresCaseSpacesAndYo() {
        assertTrue(ShellPolicy.matches(" ТЕМНАЯ   тема ", "Тема • тёмная"))
        assertTrue(ShellPolicy.matches(" ", "Аниме"))
        assertFalse(ShellPolicy.matches("тема пароль", "Тема • тёмная"))
    }

    @Test fun resumeByIdOnly() {
        assertEquals(1, ShellPolicy.position(listOf(200, 19, 3), 19))
        assertNull(ShellPolicy.position(listOf(200, 19, 3), 1))
        assertNull(ShellPolicy.position(emptyList(), 27))
    }

    @Test fun localReaderPreservesSourceOrderAndGaps() {
        val ids = listOf(17, 5, 6, 9, 20)
        val saved = setOf(9, 20, 17, 5, 44)
        assertEquals(0..1, ShellPolicy.contiguous(ids, saved, 5))
        assertEquals(3..4, ShellPolicy.contiguous(ids, saved, 9))
        assertNull(ShellPolicy.contiguous(ids, saved, 6))
        assertNull(ShellPolicy.contiguous(ids, saved, 44))
        assertNull(ShellPolicy.contiguous(ids, emptySet(), 9))
    }
}

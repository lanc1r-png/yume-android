package app.yume.android

import app.yume.android.data.*
import app.yume.android.ui.Parts
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Discovery04Test {
    private fun title(year: String? = null) = Title.fromJson(JSONObject().put("id", 42)
        .put("name", "Наруто").put("release_date", year))!!

    @Test fun spellingLayoutAndTransliteration() {
        for (text in listOf("Нрауто", "yfhenj", "Naruto", "Нарута", "нарутоо")) {
            val matcher = Discovery.Matcher(text)
            assertTrue(text, matcher.score("Наруто") > 0)
            assertTrue(text, matcher.suggestions(emptyList()).contains("Наруто"))
        }
        assertTrue(Discovery.Matcher("Kishimoto").score("Масаси Кишимото") > 0)
        assertEquals(0, Discovery.Matcher("Нрауто").score("Блич"))
        assertTrue(Discovery.Matcher("космос").score("#Космос и звёзды") > 0)
    }

    @Test fun independentSourceAndNoteIdentity() {
        assertEquals(listOf(Site.HENTAI), Discovery.sources(Site.HENTAI))
        val common = Discovery.sources(Site.RANOBE)
        assertEquals(setOf(Site.MANGA, Site.ANIME, Site.RANOBE), common.toSet())
        assertEquals(3, common.map { SearchHit(it, title()).key }.distinct().size)
        val privateRow = JSONObject("""{"site_ids":[4]}""")
        for (site in common) assertFalse(Discovery.accepts(site, privateRow))
        assertTrue(Discovery.accepts(Site.HENTAI, privateRow))
        assertFalse(Discovery.accepts(Site.MANGA, JSONObject("""{"site_ids":[1,4]}""")))
        assertTrue(Discovery.accepts(Site.MANGA, JSONObject("""{"site_ids":[1]}""")))
        for (site in Site.entries.filter { it.isBook }) {
            assertEquals(site to 42, Discovery.noteSource(title().readKeyFor(site)))
        }
    }

    @Test fun rejectIgnoredYearsAndUnknownDates() {
        assertTrue(CatalogSettings.valid("1999", "1999"))
        assertTrue(CatalogSettings.valid("1999", ""))
        assertFalse(CatalogSettings.valid("2020", "2018"))
        assertFalse(CatalogSettings.valid("20", ""))
        val period = CatalogFilter(from = 2000, to = 2004)
        val matches = listOf(title("2000-01"), title("2004"))
        assertEquals(matches, CatalogSettings.verify(period, matches + title()))
        assertThrows(IllegalStateException::class.java) { CatalogSettings.verify(period, listOf(title("2005"))) }
        assertThrows(IllegalStateException::class.java) { CatalogSettings.verify(period, listOf(title())) }
        assertEquals("2001", CatalogFilter(from = 2001, to = 2001).yearLabel)
    }

    @Test fun partIdentitySurvivesReversedOrderAndDuplicateNumbers() {
        val list = listOf(Chapter(45, "2", "2", "Путь"), Chapter(31, "1", "2", "Дом"))
        assertTrue(Parts.matches("2", "2", "Путь"))
        assertFalse(Parts.matches("2", "22", "Путь"))
        assertTrue(Parts.matches("пут", "2", "Путь"))
        assertEquals(1, (Parts.route(Site.MANGA, title(), list, emptyList(), 31) as Route.Reader).start)
        assertNull(Parts.route(Site.MANGA, title(), list, emptyList(), 2))
        val episodes = listOf(EpisodeShort(55, null, "1", "2", null))
        assertNull(Parts.route(Site.ANIME, title(), emptyList(), episodes, 1))
        assertEquals(0, (Parts.route(Site.ANIME, title(), emptyList(), episodes, 55) as Route.Player).start)
    }
}

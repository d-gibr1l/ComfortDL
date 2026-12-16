package com.comfort.app.ui.main

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Settings search's index (SUBPAGE_SEARCH_INDEX in SettingsScreen.kt) is written by hand, so it
 * drifts from the pages: Quality and Output format were never in it, and four Browser results
 * opened their page and scrolled to its end, finding nothing to flash. This reads the pages'
 * source and the English strings and checks both ways:
 *  - every entry has a row on its page that the search can scroll to and flash (a row is found by
 *    its title starting with the entry's title, as highlightRowModifier does);
 *  - every toggle row, and every heading built by hand with highlightRowModifier, is in the index,
 *    unless it's one of [NOT_SEARCHED] below.
 */
class SettingsSearchIndexTest {

    // Rows that are on a settings page but deliberately not searchable, with why.
    private val NOT_SEARCHED = mapOf(
        "export_logs" to "a button under Logs, which is searchable",
        "use_extra_arguments" to "the switch inside each engine's Extra arguments, which is searchable",
        "backup_part_cookies" to "a choice in the Back up dialog",
        "backup_part_history" to "a choice in the Back up dialog",
        "backup_part_settings" to "a choice in the Back up dialog",
        "backup_part_subscriptions" to "a choice in the Back up dialog",
        "browser_route_instagram" to "only shown with developer features on",
    )

    private val uiDir = File("src/main/java/com/comfort/app/ui/main")

    private val strings: Map<String, String> by lazy {
        val xml = File("src/main/res/values/strings.xml").readText()
        Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)
            .associate { m -> m.groupValues[1] to m.groupValues[2].replace("\\'", "'").replace("\\\"", "\"").replace("&amp;", "&") }
    }

    private fun source(name: String) = File(uiDir, name).readText()

    private val pageFiles: List<File> by lazy {
        uiDir.listFiles { f -> f.name.endsWith("Settings.kt") || f.name == "AppearanceScreen.kt" || f.name == "AboutScreen.kt" }!!.toList()
    }

    private val indexTitles: List<String> by lazy {
        Regex("""SubpageSearchEntry\(R\.string\.(\w+),""").findAll(source("SettingsScreen.kt")).map { it.groupValues[1] }.toList()
    }

    /** Titles of everything on the pages that the search can scroll to: sections, toggle rows,
     * and rows or headings given highlightRowModifier by hand. */
    private val findableRows: Set<String> by lazy {
        val all = pageFiles.joinToString("\n") { it.readText() }
        listOf(
            Regex("""\btitle = stringResource\(R\.string\.(\w+)"""),
            Regex("""highlightRowModifier\(stringResource\(R\.string\.(\w+)\)\)"""),
            Regex("""\bval (?:title|heading) = stringResource\(R\.string\.(\w+)\)"""),
            Regex("""ThemeHeading\([^,]+, stringResource\(R\.string\.(\w+)\)"""),
        ).flatMap { re -> re.findAll(all).map { it.groupValues[1] } }.toSet()
    }

    /** What must be searchable: toggle rows, and hand-built headings that flash. */
    private val rowsThatMustBeSearchable: Set<String> by lazy {
        val all = pageFiles.joinToString("\n") { it.readText() }
        (Regex("""(?:IconToggleRow|ThemeToggleRow)\([\s\S]{0,400}?\btitle = stringResource\(R\.string\.(\w+)""").findAll(all).map { it.groupValues[1] } +
            Regex("""highlightRowModifier\(stringResource\(R\.string\.(\w+)\)\)""").findAll(all).map { it.groupValues[1] }).toSet()
    }

    private fun text(key: String) = strings[key] ?: error("No English string $key")

    @Test
    fun `every search result has a row to scroll to`() {
        val rowTexts = findableRows.mapNotNull { strings[it] }
        val dead = indexTitles.filter { key -> rowTexts.none { it.startsWith(text(key), ignoreCase = true) } }
        assertTrue("Search results with no row on their page to scroll to (they glide to the page's end): $dead", dead.isEmpty())
    }

    @Test
    fun `every settings row is searchable`() {
        val indexed = indexTitles.map { text(it) }
        val missing = rowsThatMustBeSearchable
            .filter { it !in NOT_SEARCHED }
            .filter { key -> strings[key] != null && indexed.none { text(key).startsWith(it, ignoreCase = true) } }
            .sorted()
        assertTrue(
            "Settings rows missing from SUBPAGE_SEARCH_INDEX in SettingsScreen.kt (add them, or to NOT_SEARCHED with why): $missing",
            missing.isEmpty(),
        )
    }

    @Test
    fun `every setting's search words are in every language`() {
        val screen = source("SettingsScreen.kt")
        val english = Regex("""R\.string\.(\w+) to "[^"]*"""").findAll(screen.substringAfter("val SEARCH_CLUES:").substringBefore("\n)\n"))
            .map { it.groupValues[1] }.toSet()
        val local = Regex("""R\.string\.(\w+) to R\.string\.clues_(\w+)""").findAll(screen).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue("SEARCH_CLUES_LOCAL is missing: ${english - local.map { it.first }.toSet()}", (english - local.map { it.first }.toSet()).isEmpty())
        assertTrue("SEARCH_CLUES_LOCAL pairs a title with another's words: ${local.filter { it.first != it.second }}", local.all { it.first == it.second })
        val names = local.map { "clues_${it.second}" } + Regex("""R\.string\.(clues_route_\w+)""").findAll(screen).map { it.groupValues[1] }
        File("src/main/res").listFiles { f -> f.name.startsWith("values-") }!!.filter { File(it, "strings.xml").exists() }.forEach { dir ->
            val xml = File(dir, "strings.xml").readText()
            val missing = names.filter { name -> !Regex("""<string name="$name">[^<]+</string>""").containsMatchIn(xml) }
            assertTrue("${dir.name} has no search words for: $missing", missing.isEmpty())
        }
    }

    @Test
    fun `every not-searched exception is still a row`() {
        val stale = NOT_SEARCHED.keys.filter { it !in rowsThatMustBeSearchable && it !in findableRows }
        assertTrue("NOT_SEARCHED lists rows that are gone: $stale", stale.isEmpty())
    }
}

package com.getcode.buildlogic.colours

/** A colour literal found outside the theme: where it is and the text that matched. */
data class ColourLiteral(val path: String, val line: Int, val match: String) {
    /** The line Gradle prints, in the compiler's `e:` or `w:` shape so IDEs link it. */
    fun describe(error: Boolean = false): String = "${if (error) "e" else "w"}: $path:$line: colour literal " +
        "`$match` outside ui/theme; use a slot, a ComponentColors value, or mark the line " +
        "`// colour-literal: <reason>`"
}

/**
 * Finds colour literals in Kotlin source that should be a `CodeTheme.colors` slot instead: a
 * `Color(...)` built from numbers, a `Color.White`-style constant, or one of the fixed-alpha
 * palette values in `ui/theme`'s `Color.kt` (`White10`, `Black50`, `BrandDark`, ...).
 *
 * A line is let through when it, or the line above it, carries `// colour-literal: <reason>`.
 * Whole paths are let through by [isExempt]: the theme modules (where literals belong), test
 * sources, and the surfaces that stay dark in either appearance.
 */
object ColourLiterals {

    const val MARKER = "// colour-literal:"

    private val patterns = listOf(
        Regex("""\bColor\(\s*(?:0x|\d|red\s*=)[^)]*\)"""),
        Regex("""\bColor\.(?:White|Black|Red|Green|Blue|Gray|DarkGray|LightGray|Yellow|Cyan|Magenta)\b"""),
        Regex("""\b(?:White\d{2}|Black\d{2}|Gray50|BrandLight|BrandSubtle|BrandMuted|BrandDark|BrandAction|BrandOverlay|BrandAccent)\b"""),
    )

    /** Root-relative path prefixes (with `/` separators) whose files may hold literals. */
    val DEFAULT_EXEMPT = listOf(
        "ui/theme/",
        "apps/flipcash/shared/theme/",
        // Surfaces that stay dark in either appearance: the camera and what is drawn over it,
        // the bill and its art, the staff log console, the time-to-pay sheet, and the full-screen
        // media viewer. The bill editor is checked: the currency creator draws it on the page.
        "ui/scanner/",
        "apps/flipcash/features/scanner/",
        "apps/flipcash/shared/bills/",
        "apps/flipcash/features/device-logs/",
        "apps/flipcash/features/messenger/src/main/kotlin/com/flipcash/app/messenger/internal/request/TimeToPaySheet.kt",
        "apps/flipcash/shared/chat-ui/src/androidMain/kotlin/com/flipcash/shared/chat/ui/media/",
        "apps/flipcash/shared/chat-ui/src/commonMain/kotlin/com/flipcash/shared/chat/ui/media/",
        // Icon vectors written as Kotlin; their fills are tinted at the call site.
        "ui/resources/",
    )

    private val inlineBlockComment = Regex("""/\*.*?\*/""")

    private val testSourceSet = Regex("""/src/[A-Za-z]*(?:[Tt]est)[A-Za-z]*/""")

    /**
     * Whether [path] (root-relative, `/`-separated) is a file the check skips. Exemptions match
     * from the start of the path only, so a `com/getcode/ui/theme/` package inside another
     * module is still checked.
     */
    fun isExempt(path: String, exempt: List<String> = DEFAULT_EXEMPT): Boolean =
        !path.endsWith(".kt") ||
            testSourceSet.containsMatchIn("/$path") ||
            exempt.any { path.startsWith(it) }

    /** The literals in [text], the contents of the file at [path]; exemption by path is the caller's. */
    fun scan(path: String, text: String): List<ColourLiteral> {
        val lines = text.lines()
        val found = mutableListOf<ColourLiteral>()
        var inBlockComment = false
        lines.forEachIndexed { index, raw ->
            var line = raw
            if (inBlockComment) {
                val end = line.indexOf("*/")
                if (end < 0) return@forEachIndexed
                line = line.substring(end + 2)
                inBlockComment = false
            }
            line = line.replace(inlineBlockComment, " ")
            val start = line.indexOf("/*")
            if (start >= 0) {
                line = line.substring(0, start)
                inBlockComment = true
            }
            val trimmed = line.trimStart()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("import ")) return@forEachIndexed
            if (raw.contains(MARKER) || (index > 0 && lines[index - 1].trimStart().startsWith(MARKER))) return@forEachIndexed
            val code = line.substringBefore("//")
            patterns.forEach { pattern ->
                pattern.findAll(code).forEach { found += ColourLiteral(path, index + 1, it.value) }
            }
        }
        return found
    }
}

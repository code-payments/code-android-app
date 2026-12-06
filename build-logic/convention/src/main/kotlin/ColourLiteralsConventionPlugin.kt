import com.getcode.buildlogic.colours.CheckColourLiterals
import com.getcode.buildlogic.colours.ColourLiterals
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers `checkColourLiterals` on the root project: it fails on any colour literal in a main
 * source set under `ui` or `apps` outside the theme modules, so new UI reaches for a slot. The app
 * follows the system appearance (redesign PR 16), so a literal is wrong in one of the two.
 *
 * Pass `-Pflipcash.colourLiterals.strict=false` to list them as warnings instead.
 */
class ColourLiteralsConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        tasks.register("checkColourLiterals", CheckColourLiterals::class.java) {
            group = "verification"
            description = "Fails on colour literals outside ui/theme; -Pflipcash.colourLiterals.strict=false warns instead."
            sources.from(
                fileTree(layout.projectDirectory) {
                    include("ui/**/src/**/*.kt", "apps/**/src/**/*.kt")
                    exclude("**/build/**")
                },
            )
            rootDir.set(layout.projectDirectory)
            exempt.set(ColourLiterals.DEFAULT_EXEMPT)
            strict.set(
                providers.gradleProperty("flipcash.colourLiterals.strict").map { it.toBoolean() }.orElse(true),
            )
        }
        Unit
    }
}

import com.getcode.buildlogic.colours.CheckColourLiterals
import com.getcode.buildlogic.colours.ColourLiterals
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers `checkColourLiterals` on the root project: a warning for every colour literal in a
 * main source set under `ui` or `apps` outside the theme modules, so new UI reaches for a slot.
 *
 * It warns rather than fails while the feature modules still carry literals; pass
 * `-Pflipcash.colourLiterals.strict=true` to fail on any.
 */
class ColourLiteralsConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        tasks.register("checkColourLiterals", CheckColourLiterals::class.java) {
            group = "verification"
            description = "Warns about colour literals outside ui/theme; strict mode fails instead."
            sources.from(
                fileTree(layout.projectDirectory) {
                    include("ui/**/src/**/*.kt", "apps/**/src/**/*.kt")
                    exclude("**/build/**")
                },
            )
            rootDir.set(layout.projectDirectory)
            exempt.set(ColourLiterals.DEFAULT_EXEMPT)
            strict.set(
                providers.gradleProperty("flipcash.colourLiterals.strict").map { it.toBoolean() }.orElse(false),
            )
        }
        Unit
    }
}

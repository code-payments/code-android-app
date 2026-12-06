package com.getcode.buildlogic.colours

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/**
 * Fails the build on any colour literal outside the theme modules when [strict] is set (the
 * default), or reports them as warnings. See [ColourLiterals] for what counts and how a line is let
 * through.
 */
@UntrackedTask(because = "Its output is the warnings it prints, which must show on every run")
abstract class CheckColourLiterals : DefaultTask() {

    /** The Kotlin sources to scan. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The directory paths are reported relative to. */
    @get:Internal
    abstract val rootDir: DirectoryProperty

    /** Path fragments whose files may hold literals. */
    @get:Input
    abstract val exempt: ListProperty<String>

    /** Fail rather than warn. */
    @get:Input
    abstract val strict: Property<Boolean>

    @TaskAction
    fun check() {
        val root = rootDir.get().asFile
        val exemptions = exempt.get()
        val found = sources.files.asSequence()
            .map { it to it.relativeTo(root).invariantSeparatorsPath }
            .filterNot { (_, path) -> ColourLiterals.isExempt(path, exemptions) }
            .sortedBy { (_, path) -> path }
            .flatMap { (file, path) -> ColourLiterals.scan(path, file.readText()) }
            .toList()
        if (found.isEmpty()) return
        val summary = "${found.size} colour literal(s) outside ui/theme in " +
            "${found.distinctBy { it.path }.size} file(s)."
        if (strict.get()) {
            throw GradleException(found.joinToString("\n", postfix = "\n$summary") { it.describe(error = true) })
        }
        found.forEach { logger.warn(it.describe()) }
        logger.warn(summary)
    }
}

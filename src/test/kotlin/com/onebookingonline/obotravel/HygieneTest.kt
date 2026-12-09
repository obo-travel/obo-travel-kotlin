package com.onebookingonline.obotravel

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Checks of the repository itself. The tests run with the repository root as the working folder. */
class HygieneTest {
    private val root = File(".").canonicalFile
    private val skipped = setOf(".git", "build", ".gradle", ".kotlin", ".idea")

    private fun repoFiles(): List<File> =
        root.walkTopDown().onEnter { it.name !in skipped }.filter { it.isFile }.toList()

    private fun File.rel(): String = relativeTo(root).path

    @Test
    fun requiredFilesExist() {
        for (name in listOf(
            "README.md", "LICENSE", "SECURITY.md", "CHANGELOG.md", ".gitignore", "build.gradle.kts",
            "settings.gradle.kts", ".github/workflows/tests.yml", "samples/android/README.md",
        )) {
            assertTrue(File(root, name).isFile, "missing $name")
        }
        val license = File(root, "LICENSE").readText()
        assertTrue(license.startsWith("MIT License") && "Copyright (c) 2026 OneBookingOnline.com" in license)
    }

    @Test
    fun noLongDashesOrEmoji() {
        val files = repoFiles()
        assertTrue(files.size > 20, "only ${files.size} files found")
        for (file in files) {
            val text = file.readText()
            assertFalse('\u2013' in text || '\u2014' in text, "${file.rel()} contains an en or em dash")
            val emoji = text.codePoints().anyMatch { cp ->
                cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F
            }
            assertFalse(emoji, "${file.rel()} contains an emoji")
        }
    }

    @Test
    fun mainCodeNeverWaits() {
        val code = repoFiles().filter { it.rel().startsWith("src${File.separator}main") && it.extension == "kt" }
        assertTrue(code.size >= 5, "only ${code.size} code files checked")
        for (file in code) {
            val text = file.readText()
            assertFalse("delay(" in text, "${file.rel()} calls delay")
            assertFalse("Thread.sleep" in text, "${file.rel()} sleeps")
        }
    }

    @Test
    fun readmeLinksAtMostThreeTimesToTheSite() {
        val readme = File(root, "README.md").readText()
        val count = Regex("onebookingonline\\.com").findAll(readme).count()
        assertTrue(count <= 3, "README names the site $count times, at most 3")
    }

    @Test
    fun workflowRunsOnPushAndPullRequestOnly() {
        val workflow = File(root, ".github/workflows/tests.yml").readText()
        assertFalse("schedule" in workflow || "cron" in workflow, "the workflow must not run on a schedule")
        for (want in listOf(
            "push:", "pull_request:", "contents: read", "actions/checkout@v5",
            "gradle:8.14-jdk17", "gradle:8.14-jdk21", "gradle --no-daemon build",
        )) {
            assertTrue(want in workflow, "workflow misses $want")
        }
    }

    @Test
    fun androidSampleStaysShortAndOutsideTheBuild() {
        val lines = File(root, "samples/android").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .sumOf { it.readLines().size }
        assertTrue(lines in 1 until 150, "the Android sample has $lines lines")
        val build = File(root, "build.gradle.kts").readText()
        assertFalse("samples/android" in build)
        assertFalse("com.android" in build)
        assertTrue("samples/jvm" in build)
    }
}

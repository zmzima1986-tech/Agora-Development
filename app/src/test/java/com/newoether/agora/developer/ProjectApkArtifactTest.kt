package com.newoether.agora.developer

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectApkArtifactTest {
    @get:Rule val folder = TemporaryFolder()

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                for ((name, bytes) in entries) {
                    z.putNextEntry(ZipEntry(name))
                    z.write(bytes)
                    z.closeEntry()
                }
            }
        }.toByteArray()

    @Test fun extractsOneApkWithoutUsingArchivePath() {
        val apk = zip(listOf("AndroidManifest.xml" to byteArrayOf(1, 2, 3)))
        val archive = folder.newFile("artifact.zip").apply { writeBytes(zip(listOf("nested/app.apk" to apk))) }
        val output = File(folder.root, "result.apk")
        ProjectApkArtifact.extract(archive, output)
        assertArrayEquals(apk, output.readBytes())
        assertFalse(File(folder.root, "nested").exists())
    }

    @Test fun rejectsTraversalAmbiguousAndNonApkArtifactsWithoutPublishing() {
        val apk = zip(listOf("AndroidManifest.xml" to byteArrayOf(1)))
        val output = File(folder.root, "result.apk").apply { writeText("old") }
        val cases = listOf(
            listOf("../app.apk" to apk),
            listOf("a.apk" to apk, "b.apk" to apk),
            listOf("a.apk" to byteArrayOf(1, 2)),
            listOf("report.txt" to byteArrayOf(1)),
        )
        for (entries in cases) {
            val archive = folder.newFile().apply { writeBytes(zip(entries)) }
            assertTrue(runCatching { ProjectApkArtifact.extract(archive, output) }.isFailure)
            assertEquals("old", output.readText())
        }
    }

    @Test fun downloadLimitRejectsOverflow() {
        assertTrue(runCatching {
            ProjectApkArtifact.copyBounded(byteArrayOf(1, 2, 3).inputStream(), ByteArrayOutputStream(), 2)
        }.isFailure)
    }
}

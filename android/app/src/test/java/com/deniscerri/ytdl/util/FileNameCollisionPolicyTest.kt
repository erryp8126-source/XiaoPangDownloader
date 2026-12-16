package com.deniscerri.ytdl.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FileNameCollisionPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun splitsCompoundExtensionsCaseDotfilesAndMultiDotsCleanly() {
        assertEquals("文件" to ".docx", FileNameCollisionPolicy.splitStemAndExtension("文件.docx"))
        assertEquals("ARCHIVE" to ".TAR.GZ", FileNameCollisionPolicy.splitStemAndExtension("ARCHIVE.TAR.GZ"))
        assertEquals("v1.2.3.report" to ".PDF", FileNameCollisionPolicy.splitStemAndExtension("v1.2.3.report.PDF"))
        assertEquals(".gitignore" to "", FileNameCollisionPolicy.splitStemAndExtension(".gitignore"))
        assertEquals(".config" to ".json", FileNameCollisionPolicy.splitStemAndExtension(".config.json"))
        assertEquals("README" to "", FileNameCollisionPolicy.splitStemAndExtension("README"))
        assertEquals("tar.gz", FileNameCollisionPolicy.displayExtension("backup.tar.gz"))
        assertEquals("DOCX", FileNameCollisionPolicy.displayExtension("report.DOCX"))
        assertEquals("", FileNameCollisionPolicy.displayExtension("README"))
    }

    @Test
    fun resolvesThreeDownloadsIntoSameDirectoryWithoutCorruptingParentPathSegments() {
        // Regression test: old FileUtil used absolutePath.replace(nameWithoutExtension, ...),
        // which corrupted "/0/" or "/Video/" in parent paths!
        val destDir = tempFolder.newFolder("0", "Download", "Video")
        val srcDir = tempFolder.newFolder("stage")

        listOf("0.mp4", "Video.mp4", "文件.docx", "archive.tar.gz", "README", "IMAGE.PNG").forEach { name ->
            val movedPaths = mutableListOf<File>()
            repeat(3) { idx ->
                val src = File(srcDir, name).apply { writeText("payload-$name-$idx") }
                val moved = FileNameCollisionPolicy.moveFileAtomically(src, destDir, name, keepCache = false)
                assertFalse("source should be removed after move", src.exists())
                assertTrue("parent dir should never be altered", moved.parentFile?.canonicalPath == destDir.canonicalPath)
                movedPaths.add(moved)
            }
            val (stem, ext) = FileNameCollisionPolicy.splitStemAndExtension(name)
            assertEquals(
                listOf(name, "$stem (1)$ext", "$stem (2)$ext"),
                movedPaths.map { it.name }
            )
            assertEquals("payload-$name-0", movedPaths[0].readText())
            assertEquals("payload-$name-1", movedPaths[1].readText())
            assertEquals("payload-$name-2", movedPaths[2].readText())
        }
    }

    @Test
    fun resolveAvailableNameRespectsExistingNumbersAndCaseInsensitiveCollisions() {
        val existing = listOf("文件.docx", "文件 (1).docx", "photo.PNG")
        assertEquals("文件 (2).docx", FileNameCollisionPolicy.resolveAvailableName("文件.docx", existing))
        assertEquals("文件 (2).docx", FileNameCollisionPolicy.resolveAvailableName("文件 (1).docx", existing))
        assertEquals("Photo (1).png", FileNameCollisionPolicy.resolveAvailableName("Photo.png", existing))
        assertEquals(
            "Movie (2026) (1).mp4",
            FileNameCollisionPolicy.resolveAvailableName("Movie (2026).mp4", listOf("Movie (2026).mp4"))
        )
    }

    @Test
    fun concurrentAtomicMovesPreserveEveryPayloadWithoutOverwrite() {
        val destDir = tempFolder.newFolder("concurrent_dest")
        val threads = 8
        val srcFiles = (0 until threads).map { i ->
            tempFolder.newFolder("src_$i").let { dir ->
                File(dir, "sample.tar.gz").apply {
                    writeBytes(("unique-payload-$i-" + "x".repeat(4096)).toByteArray())
                }
            }
        }
        val expectedHashes = srcFiles.map { sha256(it.readBytes()) }.toSet()

        val executor = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val results = Collections.synchronizedList(ArrayList<File>())

        try {
            for (src in srcFiles) {
                executor.submit {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    results.add(FileNameCollisionPolicy.moveFileAtomically(src, destDir, src.name, keepCache = false))
                    done.countDown()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))

            val expectedNames = setOf(
                "sample.tar.gz",
                "sample (1).tar.gz",
                "sample (2).tar.gz",
                "sample (3).tar.gz",
                "sample (4).tar.gz",
                "sample (5).tar.gz",
                "sample (6).tar.gz",
                "sample (7).tar.gz"
            )
            assertEquals(expectedNames, results.map { it.name }.toSet())
            assertEquals(expectedHashes, results.map { sha256(it.readBytes()) }.toSet())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun moveFileAtomicallyFailsImmediatelyOnIoExceptionWithoutSpinning() {
        val srcDir = tempFolder.newFolder("src_io_error")
        val src = File(srcDir, "clip.mp4").apply { writeText("keep-me-intact") }
        // Using a regular file as destDir deterministically triggers IOException on both Windows and Linux.
        val regularFileAsDir = tempFolder.newFile("not_a_directory")

        var thrown: IOException? = null
        try {
            FileNameCollisionPolicy.moveFileAtomically(src, regularFileAsDir, "clip.mp4", keepCache = false)
        } catch (e: IOException) {
            thrown = e
        }

        assertTrue("Expected IOException when destination is not a directory", thrown != null)
        assertFalse(
            "Should propagate underlying IOException immediately instead of looping 1002 times",
            thrown!!.message.orEmpty().contains("Unable to allocate unique filename")
        )
        assertTrue("Source file must remain untouched on failure", src.exists())
        assertEquals("keep-me-intact", src.readText())
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

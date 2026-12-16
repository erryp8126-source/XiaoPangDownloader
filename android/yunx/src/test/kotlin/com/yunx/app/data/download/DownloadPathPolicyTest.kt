/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.download

import com.yunx.app.util.DownloadFileNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DownloadPathPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rejectsTraversalAndResolvesNumberedNonCollidingFileNameWithoutOverwritingExisting() {
        assertNull(DownloadPathPolicy.sanitize("../escape.txt", "fallback"))
        assertNull(DownloadPathPolicy.sanitize("folder/../../escape.txt", "fallback"))
        assertNull(DownloadPathPolicy.sanitize("/etc/passwd", "fallback"))
        assertEquals("fallback", DownloadPathPolicy.sanitize("...", "fallback")?.fileName)

        val root = tempFolder.newFolder("downloads")
        val existing = File(root, "公参意见表.docx").apply { writeText("existing-content") }
        val chosen1 = DownloadPathPolicy.resolveNonCollidingFileName(
            destDir = root,
            baseRoot = root,
            fileName = "公参意见表.docx",
            nowMs = 1700000000000L
        )
        assertEquals("公参意见表 (1).docx", chosen1)
        File(root, chosen1).writeText("copy-1")

        val chosen2 = DownloadPathPolicy.resolveNonCollidingFileName(
            destDir = root,
            baseRoot = root,
            fileName = "公参意见表.docx",
            nowMs = 1700000000000L
        )
        assertEquals("公参意见表 (2).docx", chosen2)
        assertEquals("existing-content", existing.readText())
        assertFalse(File(root, chosen2).exists())

        // 合法纯数字文件名不受损
        assertEquals(
            "123456",
            DownloadPathPolicy.resolveNonCollidingFileName(root, root, "123456", 1700000000000L)
        )
    }

    @Test
    fun candidateSequenceHandlesCompoundExtensionsCaseDotfilesMultiDotAndExistingNumbers() {
        // 复合扩展名 + 大小写保留
        assertEquals(
            listOf("archive.tar.gz", "archive (1).tar.gz", "archive (2).tar.gz"),
            DownloadPathPolicy.candidateSequence("archive.tar.gz").take(3).toList()
        )
        assertEquals(
            listOf("BACKUP.TAR.XZ", "BACKUP (1).TAR.XZ", "BACKUP (2).TAR.XZ"),
            DownloadPathPolicy.candidateSequence("BACKUP.TAR.XZ").take(3).toList()
        )
        assertEquals(
            listOf("v1.2.3.报告.DOCX", "v1.2.3.报告 (1).DOCX", "v1.2.3.报告 (2).DOCX"),
            DownloadPathPolicy.candidateSequence("v1.2.3.报告.DOCX").take(3).toList()
        )

        // 无扩展名 / 隐藏文件 / 编号节标题
        assertEquals(
            listOf("README", "README (1)", "README (2)"),
            DownloadPathPolicy.candidateSequence("README").take(3).toList()
        )
        assertEquals(
            listOf(".gitignore", ".gitignore (1)", ".gitignore (2)"),
            DownloadPathPolicy.candidateSequence(".gitignore").take(3).toList()
        )
        assertEquals(
            listOf(".config.json", ".config (1).json", ".config (2).json"),
            DownloadPathPolicy.candidateSequence(".config.json").take(3).toList()
        )
        assertEquals(
            listOf("01. 第一章 绪论", "01. 第一章 绪论 (1)", "01. 第一章 绪论 (2)"),
            DownloadPathPolicy.candidateSequence("01. 第一章 绪论").take(3).toList()
        )

        // 已有 (1) 顺延到 (2)，而 4 位年份 (2026) 不被改写为 (2027)
        assertEquals(
            listOf("文件 (1).docx", "文件 (2).docx", "文件 (3).docx"),
            DownloadPathPolicy.candidateSequence("文件 (1).docx").take(3).toList()
        )
        assertEquals(
            listOf("Movie (2026).mp4", "Movie (2026) (1).mp4", "Movie (2026) (2).mp4"),
            DownloadPathPolicy.candidateSequence("Movie (2026).mp4").take(3).toList()
        )
    }

    @Test
    fun normalizeFixesLegacyBrokenCompoundSuffixesAndCoreMimeTableIsAccurate() {
        assertEquals("附件 (1).docx", DownloadFileNames.normalize("附件.docx (1)"))
        assertEquals("archive (2).tar.gz", DownloadFileNames.normalize("archive.tar.gz (2)"))

        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            DownloadPathPolicy.mimeOfCore("报告.DOCX")
        )
        assertEquals("application/pdf", DownloadPathPolicy.mimeOfCore("doc.pdf"))
        assertEquals("video/mp4", DownloadPathPolicy.mimeOfCore("clip.mp4"))
        assertEquals("audio/mpeg", DownloadPathPolicy.mimeOfCore("track.mp3"))
        assertEquals("image/jpeg", DownloadPathPolicy.mimeOfCore("pic.jpg"))
        assertEquals("image/png", DownloadPathPolicy.mimeOfCore("IMAGE.PNG"))
        assertEquals("image/webp", DownloadPathPolicy.mimeOfCore("pic.webp"))
        assertEquals("application/zip", DownloadPathPolicy.mimeOfCore("pkg.zip"))
        assertEquals("application/x-7z-compressed", DownloadPathPolicy.mimeOfCore("pkg.7z"))
        assertEquals("application/gzip", DownloadPathPolicy.mimeOfCore("archive.tar.gz"))
        assertEquals("application/vnd.android.package-archive", DownloadPathPolicy.mimeOfCore("app.apk"))
        assertEquals("application/octet-stream", DownloadPathPolicy.mimeOfCore("README"))
    }

    @Test
    fun concurrentReservationsProduceDistinctSequenceWithoutCollision() {
        val root = tempFolder.newFolder("concurrent_yunx")
        val threads = 8
        val executor = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val allocated = Collections.synchronizedList(ArrayList<String>())
        val taskIds = (1L..threads.toLong()).toList()

        try {
            for (tid in taskIds) {
                executor.submit {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    val name = DownloadPathPolicy.reserveNonCollidingFileName(
                        taskId = tid,
                        destDir = root,
                        baseRoot = root,
                        fileName = "并发测试.docx"
                    )
                    allocated.add(name)
                    done.countDown()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))

            val expected = setOf(
                "并发测试.docx",
                "并发测试 (1).docx",
                "并发测试 (2).docx",
                "并发测试 (3).docx",
                "并发测试 (4).docx",
                "并发测试 (5).docx",
                "并发测试 (6).docx",
                "并发测试 (7).docx"
            )
            assertEquals(expected, allocated.toSet())
            assertEquals(threads, allocated.size)
        } finally {
            taskIds.forEach { DownloadPathPolicy.releaseTaskReservation(it) }
            executor.shutdownNow()
        }
    }

    @Test
    fun legacyReservationReleasesTokenWhenCreateNewFileThrowsIoException() {
        val baseDir = tempFolder.root
        val fileAsDestDir = tempFolder.newFile("blocking_file_as_dir")
        val scopeKey = "test-legacy:${fileAsDestDir.canonicalPath}"

        var thrown: IOException? = null
        try {
            DownloadSaver.createLegacyFileWithReservation(
                baseDir = baseDir,
                destDir = fileAsDestDir,
                fileName = "report.pdf",
                scopeKey = scopeKey
            )
        } catch (e: IOException) {
            thrown = e
        }
        assertTrue("Expected IOException when creating file inside a regular file", thrown != null)

        val tokenAfterFailure = DownloadPathPolicy.withReservationLock {
            DownloadPathPolicy.tryReserveLocked(scopeKey, "report.pdf")
        }
        try {
            assertTrue("Reservation token must be released on createNewFile IOException", tokenAfterFailure != null)
        } finally {
            DownloadPathPolicy.releaseToken(tokenAfterFailure)
        }
    }
}

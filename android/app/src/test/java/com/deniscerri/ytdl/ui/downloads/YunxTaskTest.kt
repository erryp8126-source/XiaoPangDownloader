package com.deniscerri.ytdl.ui.downloads

import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_COMPLETED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_DOWNLOADING
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_FAILED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PAUSED
import com.yunx.app.data.db.DownloadTaskEntity.Companion.STATUS_PENDING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YunxTaskTest {
    @Test
    fun mapsBothYunxDownloadEnginesToTheExistingDownloadPages() {
        assertEquals(DownloadQueueMainFragment.Page.QUEUED, task(STATUS_PENDING).page)
        assertEquals(DownloadQueueMainFragment.Page.ACTIVE, task(STATUS_DOWNLOADING).page)
        assertEquals(DownloadQueueMainFragment.Page.ACTIVE, task(STATUS_PAUSED).page)
        assertEquals(DownloadQueueMainFragment.Page.COMPLETED, task(STATUS_COMPLETED).page)
        assertEquals(DownloadQueueMainFragment.Page.FAILED, task(STATUS_FAILED).page)
        assertNull(task(-1).page)
    }

    @Test
    fun handlesUnknownAndOvershotDownloadSizes() {
        assertNull(task(STATUS_DOWNLOADING, size = 0).progress)
        assertEquals(25, task(STATUS_DOWNLOADING, received = 25).progress)
        assertEquals(100, task(STATUS_COMPLETED, received = 140).progress)
    }

    private fun task(status: Int, received: Long = 0, size: Long = 100) =
        YunxTask(1, "Example", status, received, size, false)
}

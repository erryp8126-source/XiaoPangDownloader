package com.deniscerri.ytdl.ui.downloadcard

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class MultiResultNavigationTest {
    @Test
    fun mainGraphReplacesEachDialogWhenNavigatingWithMultipleResults() {
        val graph = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(File("src/main/res/navigation/nav_graph.xml")).documentElement
        val destinations = graph.childElements().filter { it.tagName == "dialog" }.associateBy { it.id() }
        val download = "downloadBottomSheetDialog"
        val cards = "multiResultListDialog"
        val select = "selectPlaylistItemsDialog"
        val batch = "downloadMultipleBottomSheetDialog2"

        assertEquals("DownloadBottomSheetDialog", destinations.getValue(download).dialogClass())
        assertEquals("MultiResultListDialog", destinations.getValue(cards).dialogClass())
        assertEquals("SelectPlaylistItemsDialog", destinations.getValue(select).dialogClass())
        assertEquals("DownloadMultipleBottomSheetDialog", destinations.getValue(batch).dialogClass())

        val replacingActions = listOf(
            Triple(download, "action_downloadBottomSheetDialog_to_multiResultListDialog", cards),
            Triple(download, "action_downloadBottomSheetDialog_to_selectPlaylistItemsDialog", select),
            Triple(cards, "action_multiResultListDialog_to_selectPlaylistItemsDialog", select),
            Triple(select, "action_selectPlaylistItemsDialog_to_downloadBottomSheetDialog", download),
            Triple(select, "action_selectPlaylistItemsDialog_to_downloadMultipleBottomSheetDialog", batch)
        )
        for ((from, id, to) in replacingActions) {
            val action = destinations.getValue(from).childElements()
                .single { it.tagName == "action" && it.id() == id }
            assertEquals(id, to, action.getAttributeNS(APP_NS, "destination").substringAfter('/'))
            val popUpTo = action.getAttributeNS(APP_NS, "popUpTo").substringAfter('/')
            assertTrue("$id must pop a destination in the main graph", popUpTo in destinations)
            assertEquals(id, from, popUpTo)
            assertEquals(id, "true", action.getAttributeNS(APP_NS, "popUpToInclusive"))
            assertEquals(id, "true", action.getAttributeNS(APP_NS, "launchSingleTop"))
        }

        val expandAction = destinations.getValue(cards).childElements()
            .single { it.tagName == "action" && it.id() == "action_multiResultListDialog_to_downloadBottomSheetDialog" }
        assertEquals(download, expandAction.getAttributeNS(APP_NS, "destination").substringAfter('/'))
        assertEquals("true", expandAction.getAttributeNS(APP_NS, "launchSingleTop"))
    }

    private fun Element.childElements() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.id() = getAttributeNS(ANDROID_NS, "id").substringAfter('/')
    private fun Element.dialogClass() = getAttributeNS(ANDROID_NS, "name").substringAfterLast('.')

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val APP_NS = "http://schemas.android.com/apk/res-auto"
    }
}

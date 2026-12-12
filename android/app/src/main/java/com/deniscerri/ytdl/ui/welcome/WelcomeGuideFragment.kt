package com.deniscerri.ytdl.ui.welcome

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.more.settings.downloading.showStudioProxyDialog
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.StudioNetwork
import com.google.android.material.snackbar.Snackbar
import com.yunx.app.StudioOnboarding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WelcomeGuideFragment : Fragment(R.layout.fragment_welcome_guide) {
    private var selectingYunx = false
    private var selectedYunxDirectory: String? = null

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val context = requireContext()
        val granted = runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }.isSuccess
        if (!granted) {
            showPickerError()
            return@registerForActivityResult
        }
        if (selectingYunx) {
            viewLifecycleOwner.lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    StudioOnboarding.setYunxDownloadDirectory(context, uri)
                }
                if (saved) {
                    selectedYunxDirectory = uri.toString()
                    renderDetails(requireView())
                } else showPickerError()
            }
        } else {
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putString("music_path", uri.toString())
                putString("video_path", uri.toString())
            }
            renderDetails(requireView())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectingYunx = savedInstanceState?.getBoolean(SELECTING_YUNX) == true
        selectedYunxDirectory = savedInstanceState?.getString(YUNX_DIRECTORY)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<View>(R.id.open_guide).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE_URL))) }
        }
        view.findViewById<View>(R.id.studio_choose_media_directory).setOnClickListener { chooseDirectory(yunx = false) }
        view.findViewById<View>(R.id.studio_choose_yunx_directory).setOnClickListener { chooseDirectory(yunx = true) }
        view.findViewById<View>(R.id.studio_configure_welcome_proxy).setOnClickListener {
            showStudioProxyDialog(requireContext()) { this.view?.let(::renderDetails) }
        }
        renderDetails(view)
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val stored = withContext(Dispatchers.IO) { StudioOnboarding.yunxDownloadDirectory(context) }
            if (selectedYunxDirectory == null) {
                selectedYunxDirectory = stored
                renderDetails(view)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SELECTING_YUNX, selectingYunx)
        outState.putString(YUNX_DIRECTORY, selectedYunxDirectory)
    }

    private fun chooseDirectory(yunx: Boolean) {
        selectingYunx = yunx
        runCatching { folderPicker.launch(null) }.onFailure { showPickerError() }
    }

    private fun renderDetails(view: View) {
        val context = view.context
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        view.findViewById<TextView>(R.id.studio_welcome_directory_detail).text =
            prefs.getString("video_path", null)?.takeIf { it.isNotBlank() }?.let { FileUtil.formatPath(it) }
                ?: getString(R.string.studio_welcome_default_directory)
        view.findViewById<TextView>(R.id.studio_welcome_yunx_directory_detail).text =
            selectedYunxDirectory?.let { FileUtil.formatPath(it) }
                ?: getString(R.string.studio_welcome_default_directory)
        view.findViewById<TextView>(R.id.studio_welcome_proxy_detail).text =
            getString(R.string.studio_welcome_proxy_help, StudioNetwork.port(context))
    }

    private fun showPickerError() {
        view?.let { Snackbar.make(it, R.string.studio_welcome_directory_error, Snackbar.LENGTH_LONG).show() }
    }

    private companion object {
        const val GUIDE_URL = "https://ytdlnis.org"
        const val SELECTING_YUNX = "selecting_yunx"
        const val YUNX_DIRECTORY = "yunx_directory"
    }
}

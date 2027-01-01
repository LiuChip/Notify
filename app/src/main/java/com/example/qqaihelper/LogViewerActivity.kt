package com.example.qqaihelper

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File

/**
 * 应用内日志查看器。
 */
class LogViewerActivity : BaseActivity() {

    private lateinit var tvLogContent: TextView
    private lateinit var scrollView: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log_viewer)
        findViewById<android.view.View>(R.id.hubPageBack).setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<android.widget.TextView>(R.id.hubPageTitle).setText(R.string.hub_log_viewer)
        AppLogger.init(applicationContext)

        tvLogContent = findViewById(R.id.tvLogContent)
        scrollView = findViewById(R.id.scrollViewLog)

        loadLogContent()

        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hub_clear_logs)
                .setMessage(R.string.hub_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.hub_clear_action) { _, _ ->
                    AppLogger.clearLog()
                    tvLogContent.text = getString(R.string.log_cleared)
                }.show()
        }

        findViewById<Button>(R.id.btnShareLog).setOnClickListener {
            shareLogFile()
        }
    }

    private fun loadLogContent() {
        val snapshot = AppLogger.snapshot()
        if (snapshot.isNotEmpty()) {
            tvLogContent.text = snapshot
            scrollView.post {
                scrollView.fullScroll(ScrollView.FOCUS_DOWN)
            }
        } else {
            tvLogContent.text = getString(R.string.log_empty)
        }
    }

    private fun shareLogFile() {
        val snapshot = AppLogger.snapshot()
        if (snapshot.isEmpty()) return

        try {
            val folder = File(cacheDir, "diagnostics").apply { mkdirs() }
            folder.listFiles()?.forEach { it.delete() }
            val logFile = File.createTempFile("log-", ".txt", folder).apply { writeText(snapshot) }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", logFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.log_share_file_title)))
        } catch (e: Exception) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, snapshot.take(16000))
            }
            startActivity(Intent.createChooser(intent, getString(R.string.log_share_text_title)))
        }
    }
}

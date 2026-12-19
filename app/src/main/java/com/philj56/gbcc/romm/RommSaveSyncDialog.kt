package com.philj56.gbcc.romm

import android.app.Activity
import android.view.View
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.philj56.gbcc.R
import com.philj56.gbcc.databinding.DialogRommSaveSyncBinding
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

object RommSaveSyncDialog {
    private val executor = Executors.newSingleThreadExecutor()

    fun show(activity: Activity, romFile: File, onComplete: (() -> Unit)? = null) {
        if (!RommPrefs.isConfigured(activity)) {
            Toast.makeText(activity, R.string.romm_not_configured, Toast.LENGTH_SHORT).show()
            return
        }

        val binding = DialogRommSaveSyncBinding.inflate(activity.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.romm_sync_dialog_title, romFile.nameWithoutExtension))
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { onComplete?.invoke() }
            .show()

        val manager = RommSaveSyncManager(activity)
        val dateFmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)

        fun setBusy(busy: Boolean, status: String? = null) {
            binding.syncProgress.visibility = if (busy) View.VISIBLE else View.GONE
            if (status != null) {
                binding.textSyncStatus.text = status
            }
            if (busy) {
                binding.buttonSmartSync.isEnabled = false
                binding.buttonUploadSave.isEnabled = false
                binding.buttonDownloadSave.isEnabled = false
            }
        }

        fun renderInspection(inspection: SaveSyncInspection) {
            binding.syncProgress.visibility = View.GONE
            val sb = StringBuilder()
            if (inspection.mapping == null) {
                sb.append(activity.getString(R.string.romm_save_unmatched))
                binding.textSyncStatus.text = sb.toString()
                binding.buttonSmartSync.isEnabled = false
                binding.buttonUploadSave.isEnabled = false
                binding.buttonDownloadSave.isEnabled = false
                return
            }

            sb.append("RomM game: ").append(inspection.mapping.romName).append("\n\n")
            if (inspection.localSave.exists) {
                val localDate = dateFmt.format(Date(inspection.localSave.lastModifiedMs))
                val localSize = RommGameAdapter.formatSize(inspection.localSave.sizeBytes)
                sb.append("Local save: ").append(localSize).append(" (").append(localDate).append(")\n")
            } else {
                sb.append("Local save: None\n")
            }

            val remote = inspection.remoteSave
            if (remote != null) {
                val ts = RommClient.parseIsoTimestamp(remote.updatedAt.ifBlank { remote.createdAt })
                val remoteDate = if (ts > 0L) dateFmt.format(Date(ts)) else remote.updatedAt
                val remoteSize = RommGameAdapter.formatSize(remote.fileSizeBytes)
                val emu = remote.emulator?.let { " [$it]" } ?: ""
                sb.append("RomM save: ").append(remoteSize).append(emu).append(" (").append(remoteDate).append(")")
            } else {
                sb.append("RomM save: None")
            }

            binding.textSyncStatus.text = sb.toString()
            binding.buttonSmartSync.isEnabled = inspection.localSave.exists || remote != null
            binding.buttonUploadSave.isEnabled = inspection.localSave.exists
            binding.buttonDownloadSave.isEnabled = remote != null
        }

        fun runAction(label: String, action: () -> SaveSyncResult) {
            setBusy(true, label)
            executor.execute {
                val result = action()
                val msg = when (result) {
                    is SaveSyncResult.Uploaded ->
                        activity.getString(R.string.romm_save_uploaded, result.romName)
                    is SaveSyncResult.Downloaded ->
                        activity.getString(R.string.romm_save_downloaded, result.romName)
                    is SaveSyncResult.UpToDate ->
                        activity.getString(R.string.romm_save_up_to_date, result.romName)
                    is SaveSyncResult.NoSave ->
                        activity.getString(R.string.romm_save_none, result.romName)
                    is SaveSyncResult.Unmatched ->
                        activity.getString(R.string.romm_save_unmatched)
                    is SaveSyncResult.Error ->
                        activity.getString(R.string.romm_save_error, result.message)
                }
                val refreshed = try {
                    manager.inspectSyncStatus(romFile)
                } catch (_: Exception) {
                    null
                }
                activity.runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    if (refreshed != null) {
                        renderInspection(refreshed)
                    } else {
                        setBusy(false, msg)
                    }
                }
            }
        }

        binding.buttonSmartSync.setOnClickListener {
            runAction(activity.getString(R.string.romm_syncing)) { manager.smartSync(romFile) }
        }
        binding.buttonUploadSave.setOnClickListener {
            runAction(activity.getString(R.string.romm_uploading_save)) { manager.uploadSave(romFile) }
        }
        binding.buttonDownloadSave.setOnClickListener {
            runAction(activity.getString(R.string.romm_downloading_save)) { manager.downloadSave(romFile) }
        }

        executor.execute {
            try {
                val inspection = manager.inspectSyncStatus(romFile)
                activity.runOnUiThread {
                    if (dialog.isShowing) renderInspection(inspection)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (dialog.isShowing) {
                        setBusy(false, activity.getString(R.string.romm_save_error, e.message ?: "Error"))
                    }
                }
            }
        }
    }
}

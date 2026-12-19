package com.philj56.gbcc.romm

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import com.philj56.gbcc.BaseActivity
import com.philj56.gbcc.R
import com.philj56.gbcc.databinding.ActivityRommSettingsBinding
import java.util.concurrent.Executors

class RommSettingsActivity : BaseActivity() {

    private lateinit var binding: ActivityRommSettingsBinding
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRommSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val cfg = RommPrefs.load(this)
        binding.editServerUrl.setText(cfg.serverUrl)
        binding.editUsername.setText(cfg.username)
        binding.editPassword.setText(cfg.password)
        binding.switchAutoSync.isChecked = cfg.autoSyncSaves

        binding.buttonSaveSettings.setOnClickListener {
            saveCurrentFields()
            Toast.makeText(this, R.string.romm_settings_saved, Toast.LENGTH_SHORT).show()
        }

        binding.buttonTestConnection.setOnClickListener {
            val config = saveCurrentFields()
            if (!config.isConfigured) {
                showStatus(getString(R.string.romm_error_missing_url))
                return@setOnClickListener
            }
            testConnection(config)
        }

        binding.buttonOpenBrowser.setOnClickListener {
            val config = saveCurrentFields()
            if (!config.isConfigured) {
                showStatus(getString(R.string.romm_error_missing_url))
                return@setOnClickListener
            }
            startActivity(Intent(this, RommBrowserActivity::class.java))
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun saveCurrentFields(): RommConfig {
        val config = RommConfig(
            serverUrl = RommPrefs.normalizeUrl(binding.editServerUrl.text?.toString().orEmpty()),
            username = binding.editUsername.text?.toString().orEmpty().trim(),
            password = binding.editPassword.text?.toString().orEmpty(),
            autoSyncSaves = binding.switchAutoSync.isChecked
        )
        binding.editServerUrl.setText(config.serverUrl)
        RommPrefs.save(this, config)
        return config
    }

    private fun testConnection(config: RommConfig) {
        binding.testProgress.visibility = View.VISIBLE
        binding.buttonTestConnection.isEnabled = false
        showStatus(getString(R.string.romm_testing_connection))

        executor.execute {
            try {
                val res = RommClient(config).testConnection()
                val versionPart = res.serverVersion?.let { "v$it" } ?: "RomM"
                val userPart = res.username ?: getString(R.string.romm_anonymous_user)
                val msg = getString(
                    R.string.romm_connection_success,
                    versionPart,
                    userPart,
                    res.gbPlatforms,
                    res.totalPlatforms
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.testProgress.visibility = View.GONE
                    binding.buttonTestConnection.isEnabled = true
                    showStatus(msg)
                }
            } catch (e: Exception) {
                val err = getString(R.string.romm_connection_failed, e.message ?: e.javaClass.simpleName)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.testProgress.visibility = View.GONE
                    binding.buttonTestConnection.isEnabled = true
                    showStatus(err)
                }
            }
        }
    }

    private fun showStatus(message: String) {
        binding.textConnectionStatus.visibility = View.VISIBLE
        binding.textConnectionStatus.text = message
    }
}

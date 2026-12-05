package io.github.hcmus.autolognet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.hcmus.autolognet.R
import io.github.hcmus.autolognet.databinding.ActivityMainBinding
import io.github.hcmus.autolognet.service.AppContainer
import io.github.hcmus.autolognet.service.WifiWatchService
import io.github.hcmus.autolognet.state.BadgeColor
import io.github.hcmus.autolognet.state.Credentials
import io.github.hcmus.autolognet.state.TriggerSource
import io.github.hcmus.autolognet.state.UiSnapshot
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val worker = Executors.newSingleThreadExecutor()
    private var unsubscribeState: (() -> Unit)? = null
    private var savedCreds = Credentials()
    private var isBindingControls = false

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        WifiWatchService.startOrStop(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadInitialState()
        wireInteractions()
    }

    override fun onStart() {
        super.onStart()
        val controller = AppContainer.controller(this)
        unsubscribeState = controller.state.subscribe { snap ->
            runOnUiThread { renderSnapshot(snap) }
        }
        WifiWatchService.startOrStop(this)
        triggerSilentRefreshIfNeeded()
    }

    override fun onStop() {
        unsubscribeState?.invoke()
        unsubscribeState = null
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun loadInitialState() {
        val store = AppContainer.store(this)
        val cfg = store.loadConfig()
        savedCreds = store.loadCredentials()

        isBindingControls = true
        binding.chkTerms.isChecked = cfg.termsAccepted
        binding.swAutoLogin.isChecked = cfg.autoLogin
        binding.swStartOnBoot.isChecked = cfg.startOnBoot
        binding.swLoginAlerts.isChecked = cfg.showLoginAlerts
        binding.etUsername.setText(savedCreds.username)
        binding.etPassword.setText(savedCreds.password)
        isBindingControls = false
        updateConnectButtonLabel()
    }

    private fun wireInteractions() {
        val credWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!isBindingControls) {
                    updateConnectButtonLabel()
                }
            }
        }
        binding.etUsername.addTextChangedListener(credWatcher)
        binding.etPassword.addTextChangedListener(credWatcher)

        binding.chkTerms.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingControls) return@setOnCheckedChangeListener
            val store = AppContainer.store(this)
            val updated = store.loadConfig().copy(termsAccepted = isChecked)
            store.saveConfig(updated)
            AppContainer.controller(this).notifyConfigOrCredentialsUpdated()
            if (isChecked && updated.autoLogin) {
                maybeRequestNotificationPermission()
            }
            WifiWatchService.startOrStop(this)
        }

        binding.swAutoLogin.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingControls) return@setOnCheckedChangeListener
            val store = AppContainer.store(this)
            val updated = store.loadConfig().copy(autoLogin = isChecked)
            store.saveConfig(updated)
            if (isChecked) {
                maybeRequestNotificationPermission()
            }
            WifiWatchService.startOrStop(this)
        }

        binding.swStartOnBoot.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingControls) return@setOnCheckedChangeListener
            val store = AppContainer.store(this)
            store.saveConfig(store.loadConfig().copy(startOnBoot = isChecked))
        }

        binding.swLoginAlerts.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingControls) return@setOnCheckedChangeListener
            val store = AppContainer.store(this)
            store.saveConfig(store.loadConfig().copy(showLoginAlerts = isChecked))
            if (isChecked) {
                maybeRequestNotificationPermission()
            }
        }

        binding.btnBatterySettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            runCatching { startActivity(intent) }
        }

        binding.btnSaveCredentials.setOnClickListener {
            saveCredentialsFromInputs()
            AppContainer.controller(this).notifyConfigOrCredentialsUpdated()
            val msg = if (savedCreds.username.isEmpty() && savedCreds.password.isEmpty()) {
                getString(R.string.msg_creds_cleared)
            } else {
                getString(R.string.msg_creds_saved)
            }
            Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
            if (binding.swAutoLogin.isChecked && binding.chkTerms.isChecked) {
                WifiWatchService.startOrStop(this, WifiWatchService.ACTION_CONFIG_UPDATED)
            }
        }

        binding.btnConnectNow.setOnClickListener {
            if (!binding.chkTerms.isChecked) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.terms_required_title)
                    .setMessage(R.string.terms_required_body)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@setOnClickListener
            }

            if (hasUnsavedCredentialEdits()) {
                saveCredentialsFromInputs()
            }

            val store = AppContainer.store(this)
            val cfg = store.loadConfig().copy(termsAccepted = true)
            store.saveConfig(cfg)
            if (cfg.autoLogin) {
                maybeRequestNotificationPermission()
            }

            val controller = AppContainer.controller(this)
            controller.notifyConfigOrCredentialsUpdated()

            binding.btnConnectNow.isEnabled = false
            worker.execute {
                val cm = getSystemService(ConnectivityManager::class.java)
                val wifi = AppContainer.resolveCurrentWifiContext(cm)
                controller.evaluate(wifi, TriggerSource.IN_APP_MANUAL)
                runOnUiThread {
                    binding.btnConnectNow.isEnabled = true
                    WifiWatchService.startOrStop(this)
                }
            }
        }

        binding.btnOpenPortal.setOnClickListener {
            val url = AppContainer.controller(this).state.value.portalUrl
                ?: "http://www.msftconnecttest.com/redirect"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            runCatching { startActivity(intent) }.onFailure {
                Snackbar.make(binding.root, R.string.msg_no_browser, Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerSilentRefreshIfNeeded() {
        val controller = AppContainer.controller(this)
        worker.execute {
            val cm = getSystemService(ConnectivityManager::class.java)
            val wifi = AppContainer.resolveCurrentWifiContext(cm)
            if (wifi != null) {
                controller.evaluate(wifi, TriggerSource.BACKGROUND)
            }
        }
    }

    private fun saveCredentialsFromInputs() {
        val user = binding.etUsername.text?.toString()?.trim().orEmpty()
        val pass = binding.etPassword.text?.toString().orEmpty()
        val creds = Credentials(username = user, password = pass)
        AppContainer.store(this).saveCredentials(creds)
        savedCreds = creds
        updateConnectButtonLabel()
    }

    private fun hasUnsavedCredentialEdits(): Boolean {
        val user = binding.etUsername.text?.toString()?.trim().orEmpty()
        val pass = binding.etPassword.text?.toString().orEmpty()
        return user != savedCreds.username || pass != savedCreds.password
    }

    private fun updateConnectButtonLabel() {
        binding.btnConnectNow.text = if (hasUnsavedCredentialEdits()) {
            getString(R.string.btn_save_and_connect)
        } else {
            getString(R.string.btn_connect_now)
        }
    }

    private fun renderSnapshot(snapshot: UiSnapshot) {
        val dotColor = when (snapshot.badge) {
            BadgeColor.GREEN -> 0xFF22C55E.toInt()
            BadgeColor.AMBER -> 0xFFF59E0B.toInt()
            BadgeColor.GRAY -> 0xFF6B7280.toInt()
        }
        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        binding.tvStatusHeadline.text = snapshot.headline
        binding.tvStatusDetail.text = snapshot.detail
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

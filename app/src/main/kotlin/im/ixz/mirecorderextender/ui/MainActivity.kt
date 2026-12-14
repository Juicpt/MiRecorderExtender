package im.ixz.mirecorderextender.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import im.ixz.mirecorderextender.config.XposedConnection
import im.ixz.mirecorderextender.status.StatusClient

class MainActivity : ComponentActivity() {
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            model.packageChanged(intent.data?.schemeSpecificPart, intent.getIntExtra(Intent.EXTRA_UID, -1))
        }
    }

    private val model by viewModels<AppsViewModel> {
        val app = application
        viewModelFactory {
            initializer {
                AppsViewModel(
                    XposedConnection.state,
                    read = { AppCatalog.read(app) },
                    verify = { AppCatalog.verify(app, it) },
                    refreshConnection = XposedConnection::refreshAndRead,
                    inspectTargets = XposedConnection::inspectTargets,
                    diagnose = { snapshot, deadline -> StatusClient.check(app, snapshot, deadline) },
                    save = XposedConnection::save,
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            AppsScreen(state, model::onAction) {
                RecorderProbe.settingsIntent(this)?.let {
                    startActivity(it)
                    true
                } ?: false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(packages, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }, RECEIVER_NOT_EXPORTED)
        model.resume()
    }

    override fun onPause() {
        model.pause()
        unregisterReceiver(packages)
        super.onPause()
    }
}

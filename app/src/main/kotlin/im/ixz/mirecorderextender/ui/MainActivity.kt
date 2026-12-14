package im.ixz.mirecorderextender.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import im.ixz.mirecorderextender.config.XposedConnection

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppsViewModel> {
        val app = application
        viewModelFactory {
            initializer {
                AppsViewModel(
                    XposedConnection.state,
                    read = { AppCatalog.read(app) },
                    verify = { AppCatalog.verify(app, it) },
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
            AppsScreen(state, model::onAction)
        }
    }

    override fun onResume() {
        super.onResume()
        XposedConnection.refresh()
        model.refresh()
    }
}

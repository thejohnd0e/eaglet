package com.thejohnd0e.eaglet

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.thejohnd0e.eaglet.ui.EagletApp
import com.thejohnd0e.eaglet.update.canInstallUpdates
import com.thejohnd0e.eaglet.update.startInstall
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val updater get() = (application as EagletApplication).graph.updater

    /** The interface is English only, as Eagle's terms are, so system labels are English too, whatever the device language. */
    override fun attachBaseContext(base: Context) {
        val config = Configuration(base.resources.configuration).apply { setLocales(LocaleList(Locale.US)) }
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val graph = (application as EagletApplication).graph
        setContent { EagletApp(graph) }
    }

    override fun onStart() {
        super.onStart()
        updater.onAppShown()
    }

    /** Back from the setting that lets Eaglet install apps: the update goes on by itself. */
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            updater.resumeInstall(canInstallUpdates(this@MainActivity))?.let { startInstall(this@MainActivity, updater, it) }
        }
    }

    override fun onStop() {
        updater.onAppHidden()
        super.onStop()
    }
}

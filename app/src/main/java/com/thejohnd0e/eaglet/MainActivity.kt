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
import com.thejohnd0e.eaglet.ui.EagletApp
import java.util.Locale

class MainActivity : ComponentActivity() {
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
}

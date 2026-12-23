package com.thejohnd0e.eaglet

import android.app.Application

class EagletApplication : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}

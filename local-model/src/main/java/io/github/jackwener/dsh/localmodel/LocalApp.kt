package io.github.jackwener.dsh.localmodel

import android.app.Application

class LocalApp : Application() {
    val runtime by lazy { ModelRuntime(this) }
    override fun onCreate() {
        super.onCreate()
        runtime.initialize()
    }
}

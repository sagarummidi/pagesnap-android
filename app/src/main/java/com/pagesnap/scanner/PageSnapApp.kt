package com.pagesnap.scanner

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PageSnapApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Clean unreferenced temp files off the main thread on startup
        appScope.launch(container.dispatchers.io) {
            container.storage.cleanUnusedTempFiles()
        }
    }
}

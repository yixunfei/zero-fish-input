package dev.zeroinput.ime

import android.app.Application

class ZeroInputApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }

    override fun onTerminate() {
        // Android only invokes this callback for controlled emulator/test
        // termination. On physical devices process death reclaims the graph's
        // process-owned resources, so lifecycle components must not rely on it
        // for user-visible state or durable cleanup.
        graph.close()
        super.onTerminate()
    }
}


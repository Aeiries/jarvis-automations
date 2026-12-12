package io.github.aeiries.automations

import android.app.Application
import io.github.aeiries.automations.data.MacroStore

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Touch the store once so the six seed macros exist from first launch,
        // even if the engine service starts (via boot) before the UI ever opens.
        MacroStore(this).loadAll()
    }
}

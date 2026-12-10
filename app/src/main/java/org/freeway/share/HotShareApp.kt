package org.freeway.share

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.freeway.share.core.CrashGuard
import org.freeway.share.core.RemoteConfig
import org.freeway.share.core.ShareManager

class HotShareApp : Application() {

    // Lazy so Dispatchers.Main is only resolved when first used, never
    // during Application construction.
    private val appScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }

    override fun onCreate() {
        super.onCreate()
        // First thing: record any future crash so the next launch can
        // show exactly what went wrong instead of dying silently.
        try {
            CrashGuard.install(this)
        } catch (ignored: Throwable) {
        }
        // Startup steps are individually guarded: a failure in any one of
        // them (including Error-type failures) must not take the whole
        // app down before the first frame.
        try {
            ShareManager.init(this)
        } catch (ignored: Throwable) {
        }
        // Remote announcement / about / sponsors: fetched quietly in the
        // background; failures simply leave everything hidden.
        try {
            appScope.launch {
                try {
                    RemoteConfig.refresh()
                } catch (ignored: Throwable) {
                    // remote config is strictly optional
                }
            }
        } catch (ignored: Throwable) {
        }
    }
}

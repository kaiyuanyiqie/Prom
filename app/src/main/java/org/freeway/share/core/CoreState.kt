package org.freeway.share.core

import java.util.concurrent.CopyOnWriteArraySet

/** In-process observable state of the VPN core, shared by service and UI. */
object CoreState {
    enum class Phase { OFF, STARTING, ON, STOPPING }

    @Volatile
    var phase: Phase = Phase.OFF
        set(value) {
            field = value
            emit()
        }

    @Volatile
    var lastError: String? = null

    /** Latest post-connect self check verdict (see SelfCheck). */
    @Volatile
    var selfCheck: SelfCheck.Result? = null
        set(value) {
            field = value
            emit()
        }

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun emit() {
        for (listener in listeners) {
            try {
                listener()
            } catch (e: Exception) {
                // UI listeners must never break the service
            }
        }
    }

    val isOn: Boolean get() = phase == Phase.ON
    val isBusy: Boolean get() = phase == Phase.STARTING || phase == Phase.STOPPING
}

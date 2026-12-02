package co.dbdigital.alfred.assistant

import android.content.Intent
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/** Starts an activity from the assistant context (e.g. open an app on the user's behalf). */
interface ActivityStarter {
    /** Returns false when there is nothing able to start the activity right now. */
    fun start(intent: Intent): Boolean
}

/**
 * Holder for the active [AlfredSession]'s `startAssistantActivity`. The session registers in
 * `onShow` and clears in `onHide`; outside a visible session [start] returns false.
 */
@Singleton
class SessionActivityStarter @Inject constructor() : ActivityStarter {
    @Volatile private var starter: ((Intent) -> Unit)? = null

    fun set(starter: (Intent) -> Unit) {
        this.starter = starter
    }

    /**
     * Clears the registered starter. When [owner] is given, only clears if it is still the
     * registered one, so a stale session hiding can't wipe a newer session's registration.
     */
    @Synchronized
    fun clear(owner: ((Intent) -> Unit)? = null) {
        if (owner == null || starter === owner) starter = null
    }

    override fun start(intent: Intent): Boolean {
        val s = starter ?: return false
        return try {
            s(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startAssistantActivity failed", e)
            false
        }
    }

    private companion object {
        const val TAG = "Alfred/Assistant"
    }
}

package co.dbdigital.alfred.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import co.dbdigital.alfred.assistant.overlay.OverlayContent
import co.dbdigital.alfred.assistant.overlay.OverlayState
import co.dbdigital.alfred.assistant.overlay.OverlayUi
import co.dbdigital.alfred.lists.ListSyncTrigger
import co.dbdigital.alfred.ui.theme.AlfredTheme
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The assistant overlay. Hosts Compose, so it supplies its own lifecycle, view-model store and
 * saved-state registry. Each show runs a fresh [ConversationController] (fresh history) in a
 * scope that ends when the overlay hides; [ui] mirrors the active controller.
 */
class AlfredSession(
    context: Context,
    private val activityStarter: SessionActivityStarter,
    private val controllerFactory: ConversationController.Factory,
    private val listSync: ListSyncTrigger,
) : VoiceInteractionSession(context), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val _ui = MutableStateFlow(IDLE)
    val ui: StateFlow<OverlayUi> = _ui.asStateFlow()

    private var conversationScope: CoroutineScope? = null
    private var controller: ConversationController? = null

    private val starter: (Intent) -> Unit = { startAssistantActivity(it) }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // On the lock screen the screen times out after about 5 seconds, and sleeping hides the session
            // mid-answer. Keep it on while the overlay is visible; the overlay closes itself after silence.
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            installOwners(w.decorView)
        }
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
        installOwners(this)
        setContent {
            AlfredTheme {
                OverlayContent(ui = ui, onTapCard = { controller?.onCardTapped() }, onDismiss = { hide() })
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        activityStarter.set(starter)
        // onShow can arrive again while already visible; don't blip the lifecycle.
        if (lifecycleRegistry.currentState != Lifecycle.State.RESUMED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        startConversation()
    }

    override fun onHide() {
        endConversation()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        activityStarter.clear(starter)
        super.onHide()
    }

    override fun onDestroy() {
        endConversation()
        activityStarter.clear(starter)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    /** Replaces any running conversation with a new one. Called on every show, so history starts fresh. */
    private fun startConversation() {
        endConversation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errorHandler)
        val c = controllerFactory.create(scope)
        conversationScope = scope
        controller = c
        scope.launch { c.ui.collect { _ui.value = it } }
        scope.launch { c.closeRequests.collect { hide() } }
        c.start()
    }

    private fun endConversation() {
        if (controller != null) listSync.onConversationEnded()
        controller?.cancel()
        controller = null
        conversationScope?.cancel()
        conversationScope = null
        _ui.value = IDLE
    }

    private fun installOwners(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
    }

    private companion object {
        const val TAG = "Alfred/Assistant"
        val IDLE = OverlayUi(OverlayState.Idle, emptyList())
        val errorHandler = CoroutineExceptionHandler { _, e -> Log.e(TAG, "Conversation failed", e) }
    }
}

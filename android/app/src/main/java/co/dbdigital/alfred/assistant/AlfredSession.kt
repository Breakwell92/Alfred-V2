package co.dbdigital.alfred.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.ViewGroup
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
import co.dbdigital.alfred.AlfredTheme
import co.dbdigital.alfred.assistant.overlay.OverlayContent
import co.dbdigital.alfred.assistant.overlay.OverlayState
import co.dbdigital.alfred.assistant.overlay.OverlayUi
import co.dbdigital.alfred.llm.Role
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The assistant overlay. Hosts Compose, so it supplies its own lifecycle, view-model store and
 * saved-state registry. For now it shows a placeholder; Task 7 swaps [ui]'s source for the
 * conversation controller.
 */
class AlfredSession(
    context: Context,
    private val activityStarter: SessionActivityStarter,
) : VoiceInteractionSession(context), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val _ui = MutableStateFlow(
        OverlayUi(OverlayState.Idle, listOf(Role.ASSISTANT to "Alfred is here.")),
    )
    val ui: StateFlow<OverlayUi> = _ui.asStateFlow()

    private val starter: (Intent) -> Unit = { startAssistantActivity(it) }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            installOwners(w.decorView)
        }
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
        installOwners(this)
        setContent {
            AlfredTheme {
                OverlayContent(ui = ui, onTapCard = {}, onDismiss = { hide() })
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
    }

    override fun onHide() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        activityStarter.clear(starter)
        super.onHide()
    }

    override fun onDestroy() {
        activityStarter.clear(starter)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    private fun installOwners(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
    }
}

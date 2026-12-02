package co.dbdigital.alfred.assistant

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import co.dbdigital.alfred.lists.ListSyncTrigger
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class AlfredSessionService : VoiceInteractionSessionService() {
    @Inject lateinit var activityStarter: SessionActivityStarter
    @Inject lateinit var controllerFactory: ConversationController.Factory
    @Inject lateinit var listSync: ListSyncTrigger

    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        AlfredSession(this, activityStarter, controllerFactory, listSync)
}

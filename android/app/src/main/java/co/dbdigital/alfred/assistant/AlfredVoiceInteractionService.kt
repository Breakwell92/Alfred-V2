package co.dbdigital.alfred.assistant

import android.service.voice.VoiceInteractionService

/** Registers Alfred as a selectable digital assistant. Sessions come from [AlfredSessionService]. */
class AlfredVoiceInteractionService : VoiceInteractionService()

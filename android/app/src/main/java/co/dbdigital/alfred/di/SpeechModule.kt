package co.dbdigital.alfred.di

import co.dbdigital.alfred.speech.AndroidSpeechInput
import co.dbdigital.alfred.speech.AndroidSpeechOutput
import co.dbdigital.alfred.speech.SpeechInput
import co.dbdigital.alfred.speech.SpeechOutput
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SpeechModule {
    @Binds
    abstract fun speechInput(impl: AndroidSpeechInput): SpeechInput

    @Binds
    abstract fun speechOutput(impl: AndroidSpeechOutput): SpeechOutput
}

package co.dbdigital.alfred.di

import co.dbdigital.alfred.llm.LlmProvider
import co.dbdigital.alfred.llm.claude.ClaudeFactExtractor
import co.dbdigital.alfred.llm.claude.ClaudeProvider
import co.dbdigital.alfred.memory.FactExtractor
import co.dbdigital.alfred.tools.ConfirmationHandler
import co.dbdigital.alfred.tools.ToolLoop
import co.dbdigital.alfred.tools.ToolRegistry
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LlmBindingsModule {
    @Binds @Singleton
    abstract fun llmProvider(impl: ClaudeProvider): LlmProvider

    @Binds @Singleton
    abstract fun factExtractor(impl: ClaudeFactExtractor): FactExtractor
}

@Module
@InstallIn(SingletonComponent::class)
object LlmModule {
    @Provides @Singleton
    fun toolLoop(provider: LlmProvider, registry: ToolRegistry, confirm: ConfirmationHandler): ToolLoop =
        ToolLoop(provider, registry, confirm)
}

package co.dbdigital.alfred.di

import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.remote.HttpMcpClient
import co.dbdigital.alfred.remote.McpToolSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import javax.inject.Qualifier
import javax.inject.Singleton

/** A scope that lives as long as the app, for background work owned by singletons. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object RemoteModule {
    /** Shared client for Alfred's own server (MCP and, later, sync). */
    @Provides @Singleton
    fun okHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    @Provides @Singleton @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton
    fun mcpToolSource(
        http: OkHttpClient,
        settings: SettingsRepository,
        @ApplicationScope scope: CoroutineScope,
        lists: Provider<ListsRepository>,
    ): McpToolSource = McpToolSource(
        { url, token -> HttpMcpClient(url, token, http) },
        settings,
        scope,
        onReminderToolUsed = { scope.launch { lists.get().requestSync() } },
    )
}

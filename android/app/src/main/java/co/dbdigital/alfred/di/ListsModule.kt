package co.dbdigital.alfred.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.HttpSyncApi
import co.dbdigital.alfred.lists.ListsDao
import co.dbdigital.alfred.lists.ListsDatabase
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.lists.SyncApi
import co.dbdigital.alfred.lists.SyncScheduler
import co.dbdigital.alfred.lists.SyncStateStore
import co.dbdigital.alfred.lists.WorkManagerSyncScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ListsModule {
    @Provides @Singleton
    fun listsDatabase(@ApplicationContext context: Context): ListsDatabase =
        Room.databaseBuilder(context, ListsDatabase::class.java, ListsDatabase.NAME).build()

    @Provides
    fun listsDao(db: ListsDatabase): ListsDao = db.listsDao()

    @Provides @Singleton
    fun syncApi(http: OkHttpClient): SyncApi = HttpSyncApi(http)

    @Provides @Singleton
    fun syncStateStore(dataStore: DataStore<Preferences>): SyncStateStore = SyncStateStore(dataStore)

    @Provides @Singleton
    fun syncScheduler(@ApplicationContext context: Context): SyncScheduler = WorkManagerSyncScheduler(context)

    @Provides @Singleton
    fun listsRepository(
        dao: ListsDao,
        api: SyncApi,
        settings: SettingsRepository,
        syncState: SyncStateStore,
        scheduler: SyncScheduler,
    ): ListsRepository = ListsRepository(dao, api, settings, syncState, scheduler)
}

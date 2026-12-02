package co.dbdigital.alfred.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.lists.FactsDao
import co.dbdigital.alfred.lists.HttpSyncApi
import co.dbdigital.alfred.lists.ListsDao
import co.dbdigital.alfred.lists.ListsDatabase
import co.dbdigital.alfred.lists.ListsRepository
import co.dbdigital.alfred.lists.MIGRATION_1_2
import co.dbdigital.alfred.lists.MIGRATION_2_3
import co.dbdigital.alfred.lists.PeopleDao
import co.dbdigital.alfred.lists.PendingExtractionDao
import co.dbdigital.alfred.lists.SyncApi
import co.dbdigital.alfred.lists.SyncEngine
import co.dbdigital.alfred.lists.SyncScheduler
import co.dbdigital.alfred.lists.SyncStateStore
import co.dbdigital.alfred.lists.WorkManagerSyncScheduler
import co.dbdigital.alfred.memory.ExtractionQueue
import co.dbdigital.alfred.memory.ExtractionRunner
import co.dbdigital.alfred.memory.FactExtractor
import co.dbdigital.alfred.memory.MemoryRepository
import co.dbdigital.alfred.memory.WorkManagerExtractionScheduler
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.reminders.ReminderDao
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.reminders.ReminderScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ListsModule {
    @Provides @Singleton
    fun listsDatabase(@ApplicationContext context: Context): ListsDatabase =
        // Never a destructive fallback: Dan's lists live in this database.
        Room.databaseBuilder(context, ListsDatabase::class.java, ListsDatabase.NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .build()

    @Provides
    fun listsDao(db: ListsDatabase): ListsDao = db.listsDao()

    @Provides
    fun peopleDao(db: ListsDatabase): PeopleDao = db.peopleDao()

    @Provides
    fun factsDao(db: ListsDatabase): FactsDao = db.factsDao()

    @Provides
    fun reminderDao(db: ListsDatabase): ReminderDao = db.reminderDao()

    @Provides
    fun pendingExtractionDao(db: ListsDatabase): PendingExtractionDao = db.pendingExtractionDao()

    @Provides @Singleton
    fun syncApi(http: OkHttpClient): SyncApi = HttpSyncApi(http)

    @Provides @Singleton
    fun syncStateStore(dataStore: DataStore<Preferences>): SyncStateStore = SyncStateStore(dataStore)

    @Provides @Singleton
    fun syncScheduler(@ApplicationContext context: Context): SyncScheduler = WorkManagerSyncScheduler(context)

    @Provides @Singleton
    fun syncEngine(
        db: ListsDatabase,
        api: SyncApi,
        settings: SettingsRepository,
        syncState: SyncStateStore,
        scheduler: SyncScheduler,
        // Provider: ReminderScheduler depends on repositories that depend on this engine.
        reminderScheduler: Provider<ReminderScheduler>,
    ): SyncEngine = SyncEngine(db.syncDao(), api, settings, syncState, scheduler) { reminderScheduler.get().rescheduleAll() }

    @Provides @Singleton
    fun listsRepository(dao: ListsDao, engine: SyncEngine): ListsRepository = ListsRepository(dao, engine)

    @Provides @Singleton
    fun peopleRepository(dao: PeopleDao, engine: SyncEngine): PeopleRepository = PeopleRepository(dao, engine)

    @Provides @Singleton
    fun memoryRepository(dao: FactsDao, people: PeopleDao, engine: SyncEngine): MemoryRepository =
        MemoryRepository(dao, people, engine)

    @Provides @Singleton
    fun reminderRepository(dao: ReminderDao, engine: SyncEngine): ReminderRepository = ReminderRepository(dao, engine)

    @Provides @Singleton
    fun extractionQueue(@ApplicationContext context: Context, dao: PendingExtractionDao): ExtractionQueue =
        ExtractionQueue(dao, WorkManagerExtractionScheduler(context))

    @Provides
    fun extractionRunner(
        dao: PendingExtractionDao,
        extractor: FactExtractor,
        memory: MemoryRepository,
        lists: ListsRepository,
        engine: SyncEngine,
    ): ExtractionRunner = ExtractionRunner(dao, extractor, memory, requestSync = lists::requestSync, syncNow = { engine.sync() })
}

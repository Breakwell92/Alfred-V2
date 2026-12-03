package co.dbdigital.alfred.di

import android.content.Context
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.reminders.AndroidAlarms
import co.dbdigital.alfred.reminders.FireHandler
import co.dbdigital.alfred.reminders.Notifier
import co.dbdigital.alfred.reminders.ReminderNotifier
import co.dbdigital.alfred.reminders.PrefsPlannedKeys
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.reminders.ReminderScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RemindersModule {
    @Provides @Singleton
    fun notifier(@ApplicationContext context: Context): Notifier = ReminderNotifier(context)

    @Provides @Singleton
    fun fireHandler(
        reminders: ReminderRepository,
        people: PeopleRepository,
        notifier: Notifier,
        settings: SettingsRepository,
    ): FireHandler = FireHandler(
        reminders, people, notifier, clock = Instant::now,
        headsUpDays = { settings.current().birthdayHeadsUpDays },
    )

    @Provides @Singleton
    fun reminderScheduler(
        @ApplicationContext context: Context,
        reminders: ReminderRepository,
        people: PeopleRepository,
        fireHandler: FireHandler,
        settings: SettingsRepository,
    ): ReminderScheduler = ReminderScheduler(
        reminders,
        people,
        AndroidAlarms(context),
        PrefsPlannedKeys(context),
        headsUpDays = { settings.current().birthdayHeadsUpDays },
        onDueNow = fireHandler::onFire,
    )
}

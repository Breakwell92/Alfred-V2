package co.dbdigital.alfred.di

import android.content.Context
import co.dbdigital.alfred.people.PeopleRepository
import co.dbdigital.alfred.reminders.AndroidAlarms
import co.dbdigital.alfred.reminders.PrefsPlannedKeys
import co.dbdigital.alfred.reminders.ReminderRepository
import co.dbdigital.alfred.reminders.ReminderScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RemindersModule {
    @Provides @Singleton
    fun reminderScheduler(
        @ApplicationContext context: Context,
        reminders: ReminderRepository,
        people: PeopleRepository,
    ): ReminderScheduler = ReminderScheduler(reminders, people, AndroidAlarms(context), PrefsPlannedKeys(context))
}

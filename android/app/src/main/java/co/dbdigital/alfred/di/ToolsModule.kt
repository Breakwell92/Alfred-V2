package co.dbdigital.alfred.di

import co.dbdigital.alfred.assistant.ActivityStarter
import co.dbdigital.alfred.assistant.SessionActivityStarter
import co.dbdigital.alfred.contacts.AndroidContactsReader
import co.dbdigital.alfred.contacts.ContactsReader
import co.dbdigital.alfred.contacts.DaoLivePeople
import co.dbdigital.alfred.contacts.LivePeople
import co.dbdigital.alfred.remote.McpToolSource
import co.dbdigital.alfred.sms.AndroidSmsReader
import co.dbdigital.alfred.sms.AndroidSmsSender
import co.dbdigital.alfred.sms.SmsReader
import co.dbdigital.alfred.sms.SmsSender
import co.dbdigital.alfred.tools.LocalTool
import co.dbdigital.alfred.tools.LocalToolSource
import co.dbdigital.alfred.tools.ToolRegistry
import co.dbdigital.alfred.tools.local.alarm.SetAlarmTool
import co.dbdigital.alfred.tools.local.alarm.ShowAlarmsTool
import co.dbdigital.alfred.tools.local.calendar.AndroidCalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CalendarGateway
import co.dbdigital.alfred.tools.local.calendar.CreateEventTool
import co.dbdigital.alfred.tools.local.calendar.ListEventsTool
import co.dbdigital.alfred.tools.local.contacts.FindContactTool
import co.dbdigital.alfred.tools.local.sms.ReadTextsTool
import co.dbdigital.alfred.tools.local.sms.SendTextTool
import co.dbdigital.alfred.tools.local.time.GetCurrentTimeTool
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ToolsBindingsModule {
    @Binds @IntoSet
    abstract fun getCurrentTime(tool: GetCurrentTimeTool): LocalTool

    @Binds @IntoSet
    abstract fun setAlarm(tool: SetAlarmTool): LocalTool

    @Binds @IntoSet
    abstract fun showAlarms(tool: ShowAlarmsTool): LocalTool

    @Binds @IntoSet
    abstract fun listEvents(tool: ListEventsTool): LocalTool

    @Binds @IntoSet
    abstract fun createEvent(tool: CreateEventTool): LocalTool

    @Binds @IntoSet
    abstract fun findContact(tool: FindContactTool): LocalTool

    @Binds @IntoSet
    abstract fun readTexts(tool: ReadTextsTool): LocalTool

    @Binds @IntoSet
    abstract fun sendText(tool: SendTextTool): LocalTool

    @Binds
    abstract fun smsReader(impl: AndroidSmsReader): SmsReader

    @Binds
    abstract fun smsSender(impl: AndroidSmsSender): SmsSender

    @Binds
    abstract fun contactsReader(impl: AndroidContactsReader): ContactsReader

    @Binds
    abstract fun livePeople(impl: DaoLivePeople): LivePeople

    @Binds
    abstract fun calendarGateway(impl: AndroidCalendarGateway): CalendarGateway

    @Binds
    abstract fun activityStarter(impl: SessionActivityStarter): ActivityStarter
}

@Module
@InstallIn(SingletonComponent::class)
object ToolsModule {
    @Provides @Singleton
    fun clock(): Clock = Clock.systemDefaultZone()

    @Provides @Singleton
    fun toolRegistry(local: LocalToolSource, remote: McpToolSource): ToolRegistry =
        ToolRegistry(listOf(local, remote))
}

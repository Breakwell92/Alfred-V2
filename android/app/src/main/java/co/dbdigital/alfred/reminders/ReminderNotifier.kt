package co.dbdigital.alfred.reminders

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import co.dbdigital.alfred.MainActivity
import co.dbdigital.alfred.lists.GiftIdeaEntity
import co.dbdigital.alfred.lists.PersonEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words on the notifications; pure so they can be tested without Android. */
object NotificationText {
    private val DATE = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)

    /** `Today 16:00`, `Tomorrow 09:00`, otherwise `Saturday 14 March 09:00`. */
    fun spokenTime(due: LocalDateTime, today: LocalDate): String {
        val date = due.toLocalDate()
        val day = when (date) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            today.minusDays(1) -> "Yesterday"
            else -> date.format(DATE)
        }
        return "$day ${due.format(TIME)}"
    }

    fun reminderBody(due: LocalDateTime, today: LocalDate, person: PersonEntity?): String =
        spokenTime(due, today) + (person?.let { " · ${it.name}" } ?: "")

    fun headsUp(name: String, date: LocalDate, birthYear: Int?): String =
        "$name's birthday is on ${date.format(DATE)}" + (birthYear?.let { " (turning ${date.year - it})" } ?: "")

    fun birthdayToday(name: String): String = "It's $name's birthday today."

    fun giftIdeas(gifts: List<GiftIdeaEntity>): String? =
        gifts.takeIf { it.isNotEmpty() }?.joinToString(prefix = "Gift ideas: ") { it.idea }
}

/** Posts the reminder and birthday notifications. Posts nothing (and says so) without notification permission. */
class ReminderNotifier(private val context: Context, private val today: () -> LocalDate = { LocalDate.now(ALFRED_ZONE) }) : Notifier {
    private val manager = NotificationManagerCompat.from(context)

    override fun showReminder(r: ReminderEntity, person: PersonEntity?): Boolean {
        val key = reminderKey(r.id, r.fireAt)
        val body = NotificationText.reminderBody(LocalDateTime.parse(r.dueLocal), today(), person)
        val builder = base(CHANNEL_REMINDERS, key, r.text, body)
            .addAction(0, "Done", actionIntent(ReminderActionReceiver.ACTION_DONE, key))
            .addAction(0, "Snooze 1 hour", actionIntent(ReminderActionReceiver.ACTION_SNOOZE, key))
        return post(key, builder)
    }

    override fun showBirthday(p: PersonEntity, date: LocalDate, kind: BirthdayKind, gifts: List<GiftIdeaEntity>): Boolean {
        val key = birthdayKey(p.id, date, kind)
        val headline = when (kind) {
            BirthdayKind.HeadsUp -> NotificationText.headsUp(p.name, date, p.birthdayYear)
            BirthdayKind.Day -> NotificationText.birthdayToday(p.name)
        }
        val builder = base(CHANNEL_BIRTHDAYS, key, "Birthday", headline)
            .addAction(0, "Snooze 1 hour", actionIntent(ReminderActionReceiver.ACTION_SNOOZE, key))
        NotificationText.giftIdeas(gifts)?.let { builder.setStyle(NotificationCompat.BigTextStyle().bigText("$headline\n$it")) }
        return post(key, builder)
    }

    override fun cancel(key: String) {
        manager.cancel(key, NOTIFICATION_ID)
        manager.cancel(key.hashCode()) // one posted untagged by an older build
    }

    private fun base(channel: String, key: String, title: String, body: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openApp(key))

    /** Tagged with its key, so two keys never share a notification. False when not posted. */
    private fun post(key: String, builder: NotificationCompat.Builder): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        return try {
            manager.notify(key, NOTIFICATION_ID, builder.build())
            true
        } catch (e: SecurityException) {
            Log.w("Alfred/Reminders", "No permission to post notifications", e)
            false
        }
    }

    private fun openApp(key: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData(keyUri(key))
            .putExtra(EXTRA_OPEN_TAB, TAB_REMINDERS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun actionIntent(action: String, key: String): PendingIntent {
        val intent = Intent(context, ReminderActionReceiver::class.java)
            .setAction(action)
            .setData(keyUri(key))
            .putExtra(ReminderScheduler.EXTRA_KEY, key)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_BIRTHDAYS = "birthdays"

        /** [MainActivity] intent extra naming the tab to open; the Reminders tab honours "reminders". */
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_REMINDERS = "reminders"

        /** Every notification has this id; its tag (the key) tells them apart. */
        private const val NOTIFICATION_ID = 1

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_BIRTHDAYS, "Birthdays", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}

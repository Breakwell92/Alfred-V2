package co.dbdigital.alfred.ui.home

import android.content.ContentUris
import android.content.Intent
import android.provider.CalendarContract
import java.time.ZonedDateTime

fun openEventIntent(eventId: Long, start: ZonedDateTime, end: ZonedDateTime): Intent =
    Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toInstant().toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.toInstant().toEpochMilli())

package co.dbdigital.alfred.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Reads the SMS inbox. Only queries, so nothing is marked read (only the default SMS app can do that).
 * Never logs numbers or bodies.
 */
class AndroidSmsReader @Inject constructor(
    @ApplicationContext private val context: Context,
) : SmsReader {

    override suspend fun inbox(sinceMillis: Long, limit: Int): List<Sms> = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("READ_SMS not granted")
        }
        val out = mutableListOf<Sms>()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.READ),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(sinceMillis.toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            while (out.size < limit && c.moveToNext()) {
                out += Sms(
                    address = c.getString(0).orEmpty(),
                    body = c.getString(1).orEmpty(),
                    dateMillis = c.getLong(2),
                    read = c.getInt(3) != 0,
                )
            }
        }
        out
    }
}

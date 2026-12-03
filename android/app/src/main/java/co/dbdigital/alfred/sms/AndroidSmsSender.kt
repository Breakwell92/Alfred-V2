package co.dbdigital.alfred.sms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * Sends with [SmsManager] (split into parts when long) and reports [SendOutcome.Sent] only when every part's
 * sent broadcast says so within [CONFIRM_TIMEOUT_MS]. Android records the text in the SMS provider for
 * non-default apps, so it shows up in Samsung Messages. Never logs numbers or bodies.
 */
class AndroidSmsSender @Inject constructor(
    @ApplicationContext private val context: Context,
) : SmsSender {

    override suspend fun send(number: String, text: String): SendOutcome {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return SendOutcome.NotAllowed
        }
        val sms = smsManager() ?: return SendOutcome.NotAllowed
        val parts = sms.divideMessage(text)
        if (parts.isEmpty()) return SendOutcome.Failed("there was nothing to send")

        // A unique action per send, so a late broadcast from an earlier send can't be counted for this one.
        val action = "${context.packageName}.SMS_SENT.${UUID.randomUUID()}"
        val results = Channel<Int>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                results.trySend(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sentIntents = ArrayList(
                parts.indices.map {
                    PendingIntent.getBroadcast(
                        context,
                        requestCodes.incrementAndGet(),
                        Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                    )
                },
            )
            try {
                sms.sendMultipartTextMessage(number, null, parts, sentIntents, null)
            } catch (e: SecurityException) {
                return SendOutcome.NotAllowed
            } catch (e: IllegalArgumentException) {
                return SendOutcome.Failed("the number or message wasn't accepted")
            }
            return withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { awaitAll(results, parts.size) } ?: SendOutcome.Unconfirmed
        } finally {
            results.close()
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // already unregistered
            }
        }
    }

    private suspend fun awaitAll(results: Channel<Int>, count: Int): SendOutcome {
        repeat(count) {
            val code = results.receive()
            if (code != Activity.RESULT_OK) return SendOutcome.Failed(failureReason(code))
        }
        return SendOutcome.Sent
    }

    private fun smsManager(): SmsManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 10_000L
        /** Unique request codes so no two sends' PendingIntents are ever treated as the same one. */
        val requestCodes = AtomicInteger((System.currentTimeMillis() and 0xFFFFF).toInt())
    }
}

/** A short spoken reason for an `SmsManager` sent-broadcast result code. */
fun failureReason(code: Int): String = when (code) {
    SmsManager.RESULT_ERROR_NO_SERVICE -> "there's no signal"
    SmsManager.RESULT_ERROR_RADIO_OFF -> "the phone's radio is off"
    SmsManager.RESULT_ERROR_NULL_PDU -> "the message couldn't be encoded"
    SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "too many texts have been sent recently"
    SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED, SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED ->
        "Android blocked texting that short code"
    SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "the network rejected it"
    else -> "error $code"
}

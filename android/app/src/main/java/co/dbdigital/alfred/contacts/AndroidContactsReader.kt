package co.dbdigital.alfred.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Reads phone contacts. Returns an empty list without READ_CONTACTS; never logs names or numbers. */
class AndroidContactsReader @Inject constructor(
    @ApplicationContext private val context: Context,
) : ContactsReader {

    override suspend fun all(): List<PhoneContact> = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext emptyList()
        }
        try {
            read()
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    private fun read(): List<PhoneContact> {
        val names = linkedMapOf<Long, String>()
        val phones = mutableMapOf<Long, MutableList<PhoneNumber>>()
        val emails = mutableMapOf<Long, MutableList<String>>()

        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE),
            null, null, "${Phone.CONTACT_ID} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val number = c.getString(2)?.trim().orEmpty()
                names.getOrPut(id) { c.getString(1).orEmpty() }
                if (number.isNotEmpty()) {
                    phones.getOrPut(id) { mutableListOf() } += PhoneNumber(number, c.getInt(3) == Phone.TYPE_MOBILE)
                }
            }
        }
        context.contentResolver.query(
            Email.CONTENT_URI,
            arrayOf(Email.CONTACT_ID, Email.DISPLAY_NAME, Email.ADDRESS),
            null, null, "${Email.CONTACT_ID} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val address = c.getString(2)?.trim().orEmpty()
                names.getOrPut(id) { c.getString(1).orEmpty() }
                if (address.isNotEmpty()) emails.getOrPut(id) { mutableListOf() } += address
            }
        }
        return names.mapNotNull { (id, name) ->
            name.trim().takeIf { it.isNotEmpty() }?.let {
                PhoneContact(
                    name = it,
                    phones = phones[id].orEmpty().distinctBy { p -> normaliseNumber(p.number) },
                    emails = emails[id].orEmpty().distinctBy { e -> e.lowercase() },
                )
            }
        }
    }
}

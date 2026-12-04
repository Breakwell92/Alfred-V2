package co.dbdigital.alfred.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FakeKeyCipher : KeyCipher {
    override fun encrypt(plain: String): String = plain.reversed()
    override fun decrypt(cipher: String): String = cipher.reversed()
}

class SettingsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var dataStore: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
    private lateinit var repo: SettingsRepository

    @Before fun setUp() {
        dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(tmp.newFolder(), "settings.preferences_pb")
        }
        repo = SettingsRepository(dataStore, FakeKeyCipher())
    }

    @After fun tearDown() { scope.cancel() }

    @Test fun defaultsWhenEmpty() = runBlocking {
        assertEquals(AlfredSettings(null, "claude-opus-5-5", Effort.LOW, null), repo.current())
    }

    @Test fun headsUpDays_defaultSevenClamped() = runBlocking {
        assertEquals(7, repo.current().birthdayHeadsUpDays)
        repo.setBirthdayHeadsUpDays(0)
        assertEquals(0, repo.current().birthdayHeadsUpDays)
        repo.setBirthdayHeadsUpDays(14)
        assertEquals(14, repo.current().birthdayHeadsUpDays)
        repo.setBirthdayHeadsUpDays(99)
        assertEquals(30, repo.current().birthdayHeadsUpDays)
        repo.setBirthdayHeadsUpDays(-3)
        assertEquals(0, repo.current().birthdayHeadsUpDays)
    }

    @Test fun voiceDefaultsToEngineChoiceAndRoundTrips() = runBlocking {
        assertNull(repo.current().voiceName)
        repo.setVoiceName("en-gb-x-rjs-local")
        assertEquals("en-gb-x-rjs-local", repo.current().voiceName)
        repo.setVoiceName(null)
        assertNull(repo.current().voiceName)
    }

    @Test fun userNameDefaultsToNull() = runBlocking {
        assertNull(repo.current().userName)
    }

    @Test fun userNameIsTrimmed() = runBlocking {
        repo.setUserName("  Dan ")
        assertEquals("Dan", repo.current().userName)
    }

    @Test fun blankUserNameClears() = runBlocking {
        repo.setUserName("Dan")
        repo.setUserName("")
        assertNull(repo.current().userName)
        repo.setUserName("Dan")
        repo.setUserName("   ")
        assertNull(repo.current().userName)
    }

    @Test fun apiKeyStoredEncrypted() = runBlocking {
        repo.setApiKey("sk-test")
        val raw = dataStore.data.first()[stringPreferencesKey("api_key")]
        assertNotEquals("sk-test", raw)
        assertEquals("sk-test", repo.current().apiKey)
    }

    @Test fun blankApiKeyClears() = runBlocking {
        repo.setApiKey("sk-test")
        repo.setApiKey("  ")
        assertNull(repo.current().apiKey)
    }

    @Test fun decryptFailureYieldsNullKey() = runBlocking {
        repo.setApiKey("sk-test")
        val failing = object : KeyCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(cipher: String): String = throw javax.crypto.AEADBadTagException("bad")
        }
        assertNull(SettingsRepository(dataStore, failing).current().apiKey)
    }

    @Test fun providerExceptionYieldsNullKey() = runBlocking {
        repo.setApiKey("sk-test")
        val failing = object : KeyCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(cipher: String): String = throw java.security.ProviderException("keystore")
        }
        assertNull(SettingsRepository(dataStore, failing).current().apiKey)
    }

    @Test fun serverSettingsRoundTripTokenEncrypted() = runBlocking {
        assertNull(repo.current().serverUrl)
        assertNull(repo.current().serverToken)
        repo.setServer("https://mac.tail.ts.net", "secret-token")
        val raw = dataStore.data.first()[stringPreferencesKey("server_token")]
        assertNotEquals("secret-token", raw)
        assertEquals("https://mac.tail.ts.net", repo.current().serverUrl)
        assertEquals("secret-token", repo.current().serverToken)
        repo.setServer(null, "  ")
        assertNull(repo.current().serverUrl)
        assertNull(repo.current().serverToken)
    }

    @Test fun serverTokenDecryptFailureYieldsNull() = runBlocking {
        repo.setServer("https://mac.tail.ts.net", "secret-token")
        val failing = object : KeyCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(cipher: String): String = throw javax.crypto.AEADBadTagException("bad")
        }
        val s = SettingsRepository(dataStore, failing).current()
        assertNull(s.serverToken)
        assertEquals("https://mac.tail.ts.net", s.serverUrl)
    }

    @Test fun changingServerUrlResetsSince() = runBlocking {
        val syncState = co.dbdigital.alfred.lists.SyncStateStore(dataStore)
        repo.setServer("https://a.tail.ts.net", "t1")
        syncState.setSince(42)

        repo.setServer("https://a.tail.ts.net", "t2")
        assertEquals("same URL keeps since", 42L, syncState.since())

        repo.setServer("https://b.tail.ts.net", "t2")
        assertEquals(0L, syncState.since())
        assertEquals("https://b.tail.ts.net", repo.current().serverUrl)

        syncState.setSince(7)
        repo.setServer(null, null)
        assertEquals("clearing the server resets since", 0L, syncState.since())
    }
}

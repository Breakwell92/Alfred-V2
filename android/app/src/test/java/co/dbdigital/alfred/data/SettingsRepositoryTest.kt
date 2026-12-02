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

    @Test fun voiceDefaultsToEngineChoiceAndRoundTrips() = runBlocking {
        assertNull(repo.current().voiceName)
        repo.setVoiceName("en-gb-x-rjs-local")
        assertEquals("en-gb-x-rjs-local", repo.current().voiceName)
        repo.setVoiceName(null)
        assertNull(repo.current().voiceName)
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
}

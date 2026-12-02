package co.dbdigital.alfred.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import co.dbdigital.alfred.data.KeyCipher
import co.dbdigital.alfred.data.KeystoreKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun dataStore(@ApplicationContext context: Context): DataStore<Preferences> = context.settingsDataStore

    @Provides @Singleton
    fun keyCipher(): KeyCipher = KeystoreKeyCipher()

    @Provides @Singleton
    fun settingsRepository(dataStore: DataStore<Preferences>, cipher: KeyCipher): SettingsRepository =
        SettingsRepository(dataStore, cipher)
}

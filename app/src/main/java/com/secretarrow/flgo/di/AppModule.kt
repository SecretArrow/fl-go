package com.secretarrow.flgo.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.KotlinFlCore
import com.secretarrow.flgo.core.ai.AiClient
import com.secretarrow.flgo.core.chain.AnnouncementClient
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.crypto.KeystoreVault
import com.secretarrow.flgo.core.data.db.ActivityEventDao
import com.secretarrow.flgo.core.data.db.ChatSessionDao
import com.secretarrow.flgo.core.data.db.FlDatabase
import com.secretarrow.flgo.core.data.db.TaskStateDao
import com.secretarrow.flgo.core.data.repo.ActivityRepository
import com.secretarrow.flgo.core.data.repo.ActivityRepositoryImpl
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.core.data.repo.AiRepositoryImpl
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.AirdropRepositoryImpl
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.AnnouncementRepositoryImpl
import com.secretarrow.flgo.core.data.repo.CampaignRepository
import com.secretarrow.flgo.core.data.repo.CampaignRepositoryImpl
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepositoryImpl
import com.secretarrow.flgo.core.data.repo.FaucetRetryScheduler
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepositoryImpl
import com.secretarrow.flgo.core.data.repo.StatsRepository
import com.secretarrow.flgo.core.data.repo.StatsRepositoryImpl
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.data.repo.WalletRepositoryImpl
import com.secretarrow.flgo.core.net.FlHttp
import com.secretarrow.flgo.core.notifications.Notifier
import com.secretarrow.flgo.core.notifications.SystemNotifier
import com.secretarrow.flgo.work.FaucetRetrySchedulerImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private const val DATASTORE_NAME = "fl_settings"

@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    @Provides
    @Singleton
    fun provideDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            // A corrupted preferences file must not crash every DataStore read
            // (Settings would never open); fall back to empty preferences so
            // the app starts with defaults instead.
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { context.preferencesDataStoreFile(DATASTORE_NAME) },
        )

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): FlDatabase =
        Room
            .databaseBuilder(context, FlDatabase::class.java, FlDatabase.NAME)
            .addMigrations(FlDatabase.MIGRATION_2_3)
            .fallbackToDestructiveMigration(false)
            .build()

    @Provides
    fun provideTaskStateDao(db: FlDatabase): TaskStateDao = db.taskStateDao()

    @Provides
    fun provideChatSessionDao(db: FlDatabase): ChatSessionDao = db.chatSessionDao()

    @Provides
    fun provideActivityEventDao(db: FlDatabase): ActivityEventDao = db.activityEventDao()

    @Provides
    fun provideWalletDao(db: FlDatabase): com.secretarrow.flgo.core.data.db.WalletDao = db.walletDao()

    @Provides
    fun provideFaucetClaimDao(db: FlDatabase): com.secretarrow.flgo.core.data.db.FaucetClaimDao = db.faucetClaimDao()

    @Provides
    fun provideAnnouncementDao(db: FlDatabase): com.secretarrow.flgo.core.data.db.AnnouncementDao = db.announcementDao()

    @Provides
    @Singleton
    fun provideFlHttp(): FlHttp = FlHttp()

    @Provides
    @Singleton
    fun provideAnnouncementClient(http: FlHttp): AnnouncementClient = AnnouncementClient(http)

    @Provides
    @Singleton
    fun provideAiClient(http: FlHttp): AiClient = AiClient(http)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindsModule {
    @Binds
    @Singleton
    abstract fun bindFlCoreBridge(impl: KotlinFlCore): FlCoreBridge

    @Binds
    @Singleton
    abstract fun bindCryptoVault(impl: KeystoreVault): CryptoVault

    @Binds
    @Singleton
    abstract fun bindWalletRepository(impl: WalletRepositoryImpl): WalletRepository

    @Binds
    @Singleton
    abstract fun bindAirdropRepository(impl: AirdropRepositoryImpl): AirdropRepository

    @Binds
    @Singleton
    abstract fun bindStatsRepository(impl: StatsRepositoryImpl): StatsRepository

    @Binds
    @Singleton
    abstract fun bindAiRepository(impl: AiRepositoryImpl): AiRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindActivityRepository(impl: ActivityRepositoryImpl): ActivityRepository

    @Binds
    @Singleton
    abstract fun bindFaucetRepository(impl: FaucetRepositoryImpl): FaucetRepository

    @Binds
    @Singleton
    abstract fun bindAnnouncementRepository(impl: AnnouncementRepositoryImpl): AnnouncementRepository

    @Binds
    @Singleton
    abstract fun bindCampaignRepository(impl: CampaignRepositoryImpl): CampaignRepository

    @Binds
    @Singleton
    abstract fun bindFaucetRetryScheduler(impl: com.secretarrow.flgo.work.FaucetRetrySchedulerImpl): FaucetRetryScheduler

    @Binds
    @Singleton
    abstract fun bindNotifier(impl: SystemNotifier): Notifier
}

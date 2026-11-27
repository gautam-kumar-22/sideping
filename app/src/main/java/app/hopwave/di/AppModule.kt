package app.hopwave.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.hopwave.core.common.Clock
import app.hopwave.core.common.IO_DISPATCHER
import app.hopwave.core.common.SystemClock
import app.hopwave.core.contacts.ContactRepository
import app.hopwave.core.contacts.DefaultContactRepository
import app.hopwave.core.database.Migrations
import app.hopwave.core.database.HopwaveDatabase
import app.hopwave.core.database.dao.BlockedUserDao
import app.hopwave.core.database.dao.ConversationDao
import app.hopwave.core.database.dao.MessageDao
import app.hopwave.core.database.dao.UserProfileDao
import app.hopwave.core.groups.GroupStore
import app.hopwave.core.groups.RoomGroupStore
import app.hopwave.core.identity.DefaultIdentityRepository
import app.hopwave.core.identity.IdentityKeyStore
import app.hopwave.core.identity.IdentityRepository
import app.hopwave.core.identity.LibsignalIdentityKeyStore
import app.hopwave.core.location.AndroidLocationProvider
import app.hopwave.core.location.LocationProvider
import app.hopwave.core.media.AndroidImageCodec
import app.hopwave.core.media.BlobStore
import app.hopwave.core.media.EncryptedBlobStore
import app.hopwave.core.media.ImageCodec
import app.hopwave.core.messaging.BlockListPolicy
import app.hopwave.core.messaging.MessageStore
import app.hopwave.core.messaging.RoomMessageStore
import app.hopwave.core.networking.EndToEndCrypto
import app.hopwave.core.networking.PeerConnectionManager
import app.hopwave.core.networking.PeerPolicy
import app.hopwave.core.location.LocationShareStore
import app.hopwave.core.location.LocationSharing
import app.hopwave.core.location.RoomLocationShareStore
import app.hopwave.service.AppVisibility
import kotlinx.coroutines.flow.Flow
import app.hopwave.core.presence.PresenceDirectory
import app.hopwave.core.presence.PresenceRegistry
import app.hopwave.core.presence.PresenceStore
import app.hopwave.core.presence.RoomPresenceStore
import app.hopwave.core.networking.SecureChannel
import app.hopwave.core.profile.ProfilePhotos
import app.hopwave.core.profile.RoomProfilePhotos
import app.hopwave.core.relay.RelayStore
import app.hopwave.core.relay.RoomRelayStore
import app.hopwave.core.security.EnvelopeRecordCipher
import app.hopwave.core.security.KeyWrapper
import app.hopwave.core.security.KeystoreKeyWrapper
import app.hopwave.core.security.RecordCipher
import app.hopwave.core.settings.DataStoreSettingsRepository
import app.hopwave.core.settings.SettingsRepository
import app.hopwave.core.signal.LocalProtocolKeys
import app.hopwave.core.signal.ProtocolMaterialSource
import app.hopwave.core.sos.RoomSosStore
import app.hopwave.core.sos.SosStore
import app.hopwave.core.transport.NearbyConnectionsTransport
import app.hopwave.core.transport.PeerTransport
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Named(IO_DISPATCHER)
    fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Named(LocationSharing.APP_VISIBLE)
    fun appVisible(visibility: AppVisibility): Flow<Boolean> = visibility.foreground

    /** Serial dispatcher for all connection/handshake state (see PeerConnectionManager). */
    @Provides
    @Singleton
    @Named(PeerConnectionManager.NETWORK_DISPATCHER)
    fun networkDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Provides
    @Singleton
    fun recordCipher(@ApplicationContext context: Context, wrapper: KeyWrapper): RecordCipher =
        EnvelopeRecordCipher(File(context.noBackupFilesDir, "keys/record_dek.bin"), wrapper)

    @Provides
    @Singleton
    fun blobStore(@ApplicationContext context: Context, cipher: RecordCipher): BlobStore =
        EncryptedBlobStore(File(context.filesDir, "blobs"), cipher)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): HopwaveDatabase =
        Room.databaseBuilder(context, HopwaveDatabase::class.java, HopwaveDatabase.NAME)
            .addMigrations(*Migrations.ALL)
            .build()

    @Provides fun userProfileDao(db: HopwaveDatabase): UserProfileDao = db.userProfileDao()
    @Provides fun conversationDao(db: HopwaveDatabase): ConversationDao = db.conversationDao()
    @Provides fun messageDao(db: HopwaveDatabase): MessageDao = db.messageDao()
    @Provides fun blockedUserDao(db: HopwaveDatabase): BlockedUserDao = db.blockedUserDao()

    /** Identity blob lives in noBackupFilesDir so it is never included in any backup. */
    @Provides
    @Singleton
    fun identityKeyStore(
        @ApplicationContext context: Context,
        wrapper: KeyWrapper,
        @Named(IO_DISPATCHER) io: CoroutineDispatcher,
    ): IdentityKeyStore = LibsignalIdentityKeyStore(File(context.noBackupFilesDir, "identity"), wrapper, io)

    @Provides
    @Singleton
    fun settingsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.settingsDataStore
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds abstract fun clock(impl: SystemClock): Clock
    @Binds @Singleton abstract fun keyWrapper(impl: KeystoreKeyWrapper): KeyWrapper
    @Binds @Singleton abstract fun identityRepository(impl: DefaultIdentityRepository): IdentityRepository
    @Binds @Singleton abstract fun contactRepository(impl: DefaultContactRepository): ContactRepository
    @Binds abstract fun protocolMaterial(impl: LocalProtocolKeys): ProtocolMaterialSource
    @Binds abstract fun peerTransport(impl: NearbyConnectionsTransport): PeerTransport
    @Binds abstract fun secureChannel(impl: PeerConnectionManager): SecureChannel
    @Binds abstract fun endToEndCrypto(impl: PeerConnectionManager): EndToEndCrypto
    @Binds @Singleton abstract fun relayStore(impl: RoomRelayStore): RelayStore
    @Binds @Singleton abstract fun messageStore(impl: RoomMessageStore): MessageStore
    @Binds abstract fun peerPolicy(impl: BlockListPolicy): PeerPolicy
    @Binds abstract fun imageCodec(impl: AndroidImageCodec): ImageCodec
    @Binds @Singleton abstract fun profilePhotos(impl: RoomProfilePhotos): ProfilePhotos
    @Binds @Singleton abstract fun groupStore(impl: RoomGroupStore): GroupStore
    @Binds @Singleton abstract fun sosStore(impl: RoomSosStore): SosStore
    @Binds abstract fun locationProvider(impl: AndroidLocationProvider): LocationProvider
    @Binds @Singleton abstract fun presenceStore(impl: RoomPresenceStore): PresenceStore
    @Binds @Singleton abstract fun locationShareStore(impl: RoomLocationShareStore): LocationShareStore
    @Binds abstract fun presenceDirectory(impl: PresenceRegistry): PresenceDirectory
    @Binds @Singleton abstract fun settingsRepository(impl: DataStoreSettingsRepository): SettingsRepository
}

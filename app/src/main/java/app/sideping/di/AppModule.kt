package app.sideping.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.common.SystemClock
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.contacts.DefaultContactRepository
import app.sideping.core.database.Migrations
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.dao.BlockedUserDao
import app.sideping.core.database.dao.ConversationDao
import app.sideping.core.database.dao.MessageDao
import app.sideping.core.database.dao.UserProfileDao
import app.sideping.core.groups.GroupStore
import app.sideping.core.groups.RoomGroupStore
import app.sideping.core.identity.DefaultIdentityRepository
import app.sideping.core.identity.IdentityKeyStore
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LibsignalIdentityKeyStore
import app.sideping.core.location.AndroidLocationProvider
import app.sideping.core.location.LocationProvider
import app.sideping.core.media.AndroidImageCodec
import app.sideping.core.media.BlobStore
import app.sideping.core.media.EncryptedBlobStore
import app.sideping.core.media.ImageCodec
import app.sideping.core.messaging.BlockListPolicy
import app.sideping.core.messaging.MessageStore
import app.sideping.core.messaging.RoomMessageStore
import app.sideping.core.networking.EndToEndCrypto
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.location.LocationShareStore
import app.sideping.core.location.LocationSharing
import app.sideping.core.location.RoomLocationShareStore
import app.sideping.service.AppVisibility
import kotlinx.coroutines.flow.Flow
import app.sideping.core.presence.PresenceDirectory
import app.sideping.core.presence.PresenceRegistry
import app.sideping.core.presence.PresenceStore
import app.sideping.core.presence.RoomPresenceStore
import app.sideping.core.networking.SecureChannel
import app.sideping.core.profile.ProfilePhotos
import app.sideping.core.profile.RoomProfilePhotos
import app.sideping.core.relay.RelayStore
import app.sideping.core.relay.RoomRelayStore
import app.sideping.core.security.EnvelopeRecordCipher
import app.sideping.core.security.KeyWrapper
import app.sideping.core.security.KeystoreKeyWrapper
import app.sideping.core.security.RecordCipher
import app.sideping.core.settings.DataStoreSettingsRepository
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.signal.LocalProtocolKeys
import app.sideping.core.signal.ProtocolMaterialSource
import app.sideping.core.sos.RoomSosStore
import app.sideping.core.sos.SosStore
import app.sideping.core.transport.NearbyConnectionsTransport
import app.sideping.core.transport.PeerTransport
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
    fun database(@ApplicationContext context: Context): SidePingDatabase =
        Room.databaseBuilder(context, SidePingDatabase::class.java, SidePingDatabase.NAME)
            .addMigrations(*Migrations.ALL)
            .build()

    @Provides fun userProfileDao(db: SidePingDatabase): UserProfileDao = db.userProfileDao()
    @Provides fun conversationDao(db: SidePingDatabase): ConversationDao = db.conversationDao()
    @Provides fun messageDao(db: SidePingDatabase): MessageDao = db.messageDao()
    @Provides fun blockedUserDao(db: SidePingDatabase): BlockedUserDao = db.blockedUserDao()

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

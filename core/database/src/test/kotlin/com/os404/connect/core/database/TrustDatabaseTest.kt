package com.os404.connect.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.os404.connect.core.protocol.DeviceType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrustDatabaseTest {

    private lateinit var db: ConnectDatabase
    private lateinit var repo: TrustRepository

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ConnectDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = TrustRepository(db.trustedDeviceDao(), db.deviceHistoryDao())
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `trusted device persistence, fingerprint mismatch, rename and revocation`() = runBlocking {
        val fp = "a".repeat(64)
        assertEquals(TrustStatus.UNKNOWN, repo.checkTrust("laptop-1", fp))

        repo.recordPaired(
            deviceId = "laptop-1",
            deviceName = "404OS Laptop",
            deviceType = DeviceType.LAPTOP,
            certFingerprint = fp,
            ipAddress = "192.168.1.10",
            tcpPort = 17161,
            capabilities = listOf("clipboard", "battery"),
            nowEpochSecs = 1_700_000_000L
        )

        assertEquals(TrustStatus.TRUSTED, repo.checkTrust("laptop-1", fp))
        assertEquals(TrustStatus.FINGERPRINT_MISMATCH, repo.checkTrust("laptop-1", "b".repeat(64)))

        repo.renameDevice("laptop-1", "Workstation", nowEpochSecs = 1_700_000_050L)
        val trusted = repo.observeTrustedDevices().first()
        assertEquals(1, trusted.size)
        assertEquals("Workstation", trusted[0].deviceName)

        assertTrue(repo.revokeDevice("laptop-1", nowEpochSecs = 1_700_000_100L))
        assertEquals(TrustStatus.REVOKED, repo.checkTrust("laptop-1", fp))
        assertTrue(repo.observeTrustedDevices().first().isEmpty())

        val history = repo.observeRecentHistory().first()
        assertEquals(listOf("REVOKED", "RENAMED", "PAIRED"), history.map { it.eventType })
    }

    @Test
    fun `explicit room migrations 1 to 2 to 3 preserve paired devices and add sync tables`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `trusted_devices` (
                                `deviceId` TEXT NOT NULL,
                                `deviceName` TEXT NOT NULL,
                                `deviceType` TEXT NOT NULL,
                                `certFingerprint` TEXT NOT NULL,
                                `lastIpAddress` TEXT,
                                `lastTcpPort` INTEGER NOT NULL,
                                `capabilitiesCsv` TEXT NOT NULL,
                                `pairedAtEpochSecs` INTEGER NOT NULL,
                                `lastSeenEpochSecs` INTEGER NOT NULL,
                                `lastSyncEpochSecs` INTEGER,
                                `revoked` INTEGER NOT NULL,
                                `revokedAtEpochSecs` INTEGER,
                                `autoReconnect` INTEGER NOT NULL,
                                PRIMARY KEY(`deviceId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `device_history` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `deviceId` TEXT NOT NULL,
                                `deviceName` TEXT NOT NULL,
                                `eventType` TEXT NOT NULL,
                                `details` TEXT NOT NULL,
                                `timestampEpochSecs` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.use { sqlDb ->
            sqlDb.execSQL(
                "INSERT INTO trusted_devices VALUES ('dev-mig-1', 'Arch Laptop', 'laptop', '${"c".repeat(64)}', '10.0.0.5', 17161, 'clipboard', 100, 100, 100, 0, NULL, 1)"
            )
        }

        val migratedDb = Room.databaseBuilder(ctx, ConnectDatabase::class.java, dbName)
            .addMigrations(ConnectDatabase.MIGRATION_1_2, ConnectDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val loaded = runBlocking { migratedDb.trustedDeviceDao().getById("dev-mig-1") }
            assertEquals("Arch Laptop", loaded?.deviceName)
            runBlocking {
                migratedDb.offlineSyncEventDao().enqueue(
                    OfflineSyncEventEntity(
                        eventId = "evt-offline-1",
                        targetDeviceId = "dev-mig-1",
                        packetType = "clipboard.update",
                        payloadJson = "{}",
                        createdAtEpochSecs = 1000L,
                        expiresAtEpochSecs = 2000L
                    )
                )
                assertEquals(1, migratedDb.offlineSyncEventDao().listPending(1500L).size)
                migratedDb.sharedLinkDao().upsert(
                    SharedLinkEntity("link-1", "dev-mig-1", "outbound", "https://404os.org", "404OS", false, 1500L)
                )
            }
        } finally {
            migratedDb.close()
            ctx.deleteDatabase(dbName)
        }
    }
}

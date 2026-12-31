package org.uci.proxy.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * El esquema exportado (`database/schemas`) es el que leen las bases ya instaladas: estas pruebas comprueban que coincide
 * con el código y que la migración desde la versión 1 llega a él.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SchemaTest {
    private val dir = Files.createTempDirectory("proxyuci-schema")
    private val file = dir.resolve(DATABASE_FILE)
    private val schemas: Path = sequenceOf("schemas", "database/schemas").map { Path(it) }.first { it.isDirectory() }
    private val helper = MigrationTestHelper(schemas, file, BundledSQLiteDriver(), ProxyDatabase::class)

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `Room opens a database created from the exported schema of the current version`() = runTest {
        helper.createDatabase(CURRENT_VERSION).close()

        val database = Room.databaseBuilder<ProxyDatabase>(file.toString()).buildProxyDatabase(Dispatchers.IO)
        try {
            assertEquals(0, database.trafficDao().deleteBefore(Int.MAX_VALUE))
        } finally {
            database.close()
        }
    }

    @Test
    fun `the migration from version 1 reaches the exported schema and keeps the log`() {
        // La versión 1, como la creaba Room: solo el registro.
        BundledSQLiteDriver().open(file.toString()).apply {
            execSQL(
                "CREATE TABLE `log_record` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `epochMillis` INTEGER NOT NULL, " +
                    "`level` TEXT NOT NULL, `tag` TEXT NOT NULL, `message` TEXT NOT NULL)",
            )
            execSQL("CREATE INDEX `index_log_record_epochMillis` ON `log_record` (`epochMillis`)")
            execSQL("INSERT INTO log_record (epochMillis, level, tag, message) VALUES (1, 'INFO', 'Tunnel', 'hola')")
            execSQL("PRAGMA user_version = 1")
            close()
        }

        val connection = helper.runMigrationsAndValidate(CURRENT_VERSION, listOf(MIGRATION_1_2))
        val count = connection.prepare("SELECT COUNT(*) FROM log_record").use {
            it.step()
            it.getLong(0)
        }
        connection.close()
        assertEquals(1, count)
    }

    private companion object {
        const val CURRENT_VERSION = 2
    }
}

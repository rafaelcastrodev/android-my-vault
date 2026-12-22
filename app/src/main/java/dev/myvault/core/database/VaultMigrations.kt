package dev.myvault.core.database

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Manual Room migrations, each tested with `MigrationTestHelper` under
 * SQLCipher (ADR 0007, rule 16 of the spec). Never edit a released step.
 */
object VaultMigrations {
    /**
     * v1 → v2 (M6, ADR 0011 D6): plaintext SHA-256 of the content, nullable
     * (rows from v1 have none), with a unique index for deduplication. SQLite
     * unique indexes accept any number of NULLs.
     */
    val MIGRATION_1_2: Migration =
        object : Migration(1, 2) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `media_items` ADD COLUMN `contentSha256` BLOB")
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_media_items_contentSha256` " +
                        "ON `media_items` (`contentSha256`)",
                )
            }
        }

    /**
     * v2 → v3 (M14, ADR 0019 D2): key/value preferences (auto-lock time,
     * gallery order) inside the encrypted database. Existing rows are not
     * touched; a missing key means the default.
     */
    val MIGRATION_2_3: Migration =
        object : Migration(2, 3) {
            override suspend fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `app_settings` " +
                        "(`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
                )
            }
        }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}

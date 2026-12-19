package me.diamondforge.tokn.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.diamondforge.tokn.data.db.dao.GroupDao
import me.diamondforge.tokn.data.db.dao.OtpAccountDao
import me.diamondforge.tokn.data.db.entity.GroupEntity
import me.diamondforge.tokn.data.db.entity.OtpAccountEntity
import org.json.JSONArray
import org.json.JSONException

@Database(
    entities = [OtpAccountEntity::class, GroupEntity::class],
    version = 8,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun otpAccountDao(): OtpAccountDao
    abstract fun groupDao(): GroupDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN `group` TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN custom_icon_blob BLOB")
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN icon_pack_id TEXT")
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN icon_pack_file TEXT")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN usage_count INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN last_used_at INTEGER NOT NULL DEFAULT 0")
            }
        }

        // v5 changes the semantics of the `group` column from a single
        // string to a JSON-encoded list of strings.
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE otp_accounts SET `group` = NULL WHERE `group` = ''")
                db.rewriteGroupColumn { JSONArray().put(it).toString() }
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_accounts ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `groups` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`name` TEXT NOT NULL COLLATE NOCASE, " +
                            "`color_argb` INTEGER, " +
                            "`sort_order` INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_groups_name` ON `groups` (`name`)"
                )
            }
        }

        // The old 4 -> 5 migration wrote SQL literals like ['Mom''s'] instead of
        // JSON, which broke group names containing ' or \. Repair what it left behind.
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.rewriteGroupColumn(::repairGroupsJson)

                val renames = mutableListOf<Pair<Long, String>>()
                db.query("SELECT id, name FROM groups").use { c ->
                    while (c.moveToNext()) {
                        unquoteLegacyGroup(c.getString(1))?.let { renames += c.getLong(0) to it }
                    }
                }
                renames.forEach { (id, name) ->
                    db.execSQL(
                        "DELETE FROM groups WHERE id = ? AND EXISTS " +
                                "(SELECT 1 FROM groups WHERE name = ? AND id != ?)",
                        arrayOf<Any>(id, name, id),
                    )
                    db.execSQL("UPDATE groups SET name = ? WHERE id = ?", arrayOf<Any>(name, id))
                }
            }
        }
    }
}

private val legacyGroupLiteral = Regex("""\['((?:[^']|'')*)'\]""", RegexOption.DOT_MATCHES_ALL)

private fun unquoteLegacyGroup(value: String): String? =
    legacyGroupLiteral.matchEntire(value)?.groupValues?.get(1)?.replace("''", "'")

private fun repairGroupsJson(raw: String): String? {
    unquoteLegacyGroup(raw)?.let { return JSONArray().put(it).toString() }
    val arr = try {
        JSONArray(raw)
    } catch (_: JSONException) {
        return null
    }
    val names = List(arr.length()) { arr.getString(it) }
    val fixed = names.map { unquoteLegacyGroup(it) ?: it }
    return if (fixed == names) null else JSONArray(fixed).toString()
}

private fun SupportSQLiteDatabase.rewriteGroupColumn(transform: (String) -> String?) {
    val updates = mutableListOf<Pair<Long, String>>()
    query("SELECT id, `group` FROM otp_accounts WHERE `group` IS NOT NULL").use { c ->
        while (c.moveToNext()) {
            transform(c.getString(1))?.let { updates += c.getLong(0) to it }
        }
    }
    updates.forEach { (id, value) ->
        execSQL("UPDATE otp_accounts SET `group` = ? WHERE id = ?", arrayOf<Any>(value, id))
    }
}

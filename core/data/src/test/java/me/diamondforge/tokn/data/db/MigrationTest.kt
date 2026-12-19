package me.diamondforge.tokn.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import me.diamondforge.tokn.data.db.entity.OtpAccountEntity
import me.diamondforge.tokn.data.db.entity.toDomain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {

    private lateinit var db: SupportSQLiteDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) = db.execSQL(CREATE_V1)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(callback)
            .build()
        db = FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `chain from 1 to 5 keeps the row and adds the new columns`() {
        db.execSQL(
            "INSERT INTO otp_accounts " +
                    "(issuer,accountName,secret,algorithm,digits,period,counter,type,sortOrder) " +
                    "VALUES ('ACME','alice','SEC','SHA1',6,30,0,'TOTP',0)",
        )

        AppDatabase.MIGRATION_1_2.migrate(db)
        db.execSQL("UPDATE otp_accounts SET `group` = 'Work'")
        AppDatabase.MIGRATION_2_3.migrate(db)
        AppDatabase.MIGRATION_3_4.migrate(db)
        AppDatabase.MIGRATION_4_5.migrate(db)
        AppDatabase.MIGRATION_5_6.migrate(db)

        db.query("SELECT `group`, usage_count, last_used_at, icon_pack_id, deleted_at FROM otp_accounts")
            .use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("[\"Work\"]", c.getString(0))
                assertEquals(0, c.getInt(1))
                assertEquals(0L, c.getLong(2))
                assertTrue(c.isNull(3))
                assertEquals(0L, c.getLong(4))
            }
    }

    @Test
    fun `migration 6 to 7 creates an empty groups table and leaves otp_accounts untouched`() {
        db.execSQL(
            "INSERT INTO otp_accounts " +
                    "(issuer,accountName,secret,algorithm,digits,period,counter,type,sortOrder) " +
                    "VALUES ('ACME','alice','SEC','SHA1',6,30,0,'TOTP',0)",
        )

        AppDatabase.MIGRATION_1_2.migrate(db)
        db.execSQL("UPDATE otp_accounts SET `group` = 'Work'")
        AppDatabase.MIGRATION_2_3.migrate(db)
        AppDatabase.MIGRATION_3_4.migrate(db)
        AppDatabase.MIGRATION_4_5.migrate(db)
        AppDatabase.MIGRATION_5_6.migrate(db)
        AppDatabase.MIGRATION_6_7.migrate(db)

        db.query("SELECT `group` FROM otp_accounts").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("[\"Work\"]", c.getString(0))
        }
        db.query("SELECT COUNT(*) FROM groups").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
    }

    @Test
    fun `migration 4 to 5 wraps a plain group as a json list and decodes back`() {
        toV4()
        insertWithGroup("Work")
        AppDatabase.MIGRATION_4_5.migrate(db)

        val raw = singleGroupColumn()
        assertEquals("[\"Work\"]", raw)
        assertEquals(listOf("Work"), entityWithGroups(raw).toDomain().groups)
    }

    @Test
    fun `migration 4 to 5 keeps apostrophes, backslashes and quotes in group names`() {
        val names = listOf("Mom's", "C:\\new", "x\\q", "say \"hi\"", "[a, b]")
        val decoded = names.associateWith { name ->
            db.execSQL("DROP TABLE otp_accounts")
            db.execSQL(CREATE_V1)
            toV4()
            insertWithGroup(name)
            AppDatabase.MIGRATION_4_5.migrate(db)
            entityWithGroups(singleGroupColumn()).toDomain().groups
        }

        assertEquals(names.associateWith { listOf(it) }, decoded)
    }

    @Test
    fun `migration 4 to 5 nulls out empty group strings`() {
        toV4()
        insertWithGroup("")
        AppDatabase.MIGRATION_4_5.migrate(db)

        db.query("SELECT `group` FROM otp_accounts").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
        }
    }

    @Test
    fun `migration 4 to 5 leaves null groups untouched`() {
        toV4()
        insertWithGroup(null)
        AppDatabase.MIGRATION_4_5.migrate(db)

        db.query("SELECT `group` FROM otp_accounts").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
        }
    }

    @Test
    fun `migration 7 to 8 repairs group values written by the old 4 to 5 migration`() {
        toV7()
        val legacy = mapOf(
            "['Work']" to listOf("Work"),
            "['Mom''s']" to listOf("Mom's"),
            "['C:\\new']" to listOf("C:\\new"),
            "[\"['Mom''s']\",\"Home\"]" to listOf("Mom's", "Home"),
            "[\"Work\"]" to listOf("Work"),
        )
        legacy.keys.forEach { insertWithGroup(it) }

        AppDatabase.MIGRATION_7_8.migrate(db)

        val rows = db.query("SELECT `group` FROM otp_accounts ORDER BY id").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        assertEquals(legacy.values.toList(), rows.map { entityWithGroups(it).toDomain().groups })
        assertTrue(rows.none { it.contains("['") })
    }

    @Test
    fun `migration 7 to 8 renames broken group rows and drops duplicates`() {
        toV7()
        val insert = "INSERT INTO groups (name, color_argb, sort_order) VALUES (?, ?, ?)"
        db.execSQL(insert, arrayOf<Any?>("['Mom''s']", 1, 0))
        db.execSQL(insert, arrayOf<Any?>("['Work']", null, 1))
        db.execSQL(insert, arrayOf<Any?>("work", null, 2))

        AppDatabase.MIGRATION_7_8.migrate(db)

        val names = db.query("SELECT name, color_argb FROM groups ORDER BY sort_order").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) }
        }
        assertEquals(listOf("Mom's" to 1, "work" to 0), names)
    }

    private fun toV4() {
        AppDatabase.MIGRATION_1_2.migrate(db)
        AppDatabase.MIGRATION_2_3.migrate(db)
        AppDatabase.MIGRATION_3_4.migrate(db)
    }

    private fun toV7() {
        toV4()
        AppDatabase.MIGRATION_4_5.migrate(db)
        AppDatabase.MIGRATION_5_6.migrate(db)
        AppDatabase.MIGRATION_6_7.migrate(db)
    }

    private fun insertWithGroup(group: String?) {
        db.execSQL(
            "INSERT INTO otp_accounts " +
                    "(issuer,accountName,secret,algorithm,digits,period,counter,type,sortOrder,`group`) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>("i", "n", "s", "SHA1", 6, 30, 0, "TOTP", 0, group),
        )
    }

    private fun singleGroupColumn(): String? =
        db.query("SELECT `group` FROM otp_accounts").use { c ->
            c.moveToFirst()
            if (c.isNull(0)) null else c.getString(0)
        }

    private fun entityWithGroups(raw: String?) = OtpAccountEntity(
        id = 1,
        issuer = "i",
        accountName = "n",
        secret = "s",
        algorithm = "SHA1",
        digits = 6,
        period = 30,
        counter = 0,
        type = "TOTP",
        sortOrder = 0,
        groupsJson = raw,
    )

    private companion object {
        const val CREATE_V1 =
            "CREATE TABLE otp_accounts (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "issuer TEXT NOT NULL, " +
                    "accountName TEXT NOT NULL, " +
                    "secret TEXT NOT NULL, " +
                    "algorithm TEXT NOT NULL, " +
                    "digits INTEGER NOT NULL, " +
                    "period INTEGER NOT NULL, " +
                    "counter INTEGER NOT NULL, " +
                    "type TEXT NOT NULL, " +
                    "sortOrder INTEGER NOT NULL)"
    }
}

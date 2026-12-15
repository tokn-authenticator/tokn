package me.diamondforge.tokn.importer.otpauth

import me.diamondforge.tokn.domain.model.OtpAccount
import me.diamondforge.tokn.domain.model.OtpAlgorithm
import me.diamondforge.tokn.domain.model.OtpType
import me.diamondforge.tokn.importer.ImportOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-trip tests: [OtpAuthMigrationExporter] output must be accepted by
 * [OtpAuthMigrationImporter] (the same parser that handles Google Authenticator's own
 * exports), preserving every field we support.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OtpAuthMigrationExporterTest {

    private val exporter = OtpAuthMigrationExporter()
    private val importer = OtpAuthMigrationImporter()

    private fun account(
        issuer: String = "Issuer",
        name: String = "user@example.com",
        secret: String = "JBSWY3DPEHPK3PXP",
        algorithm: OtpAlgorithm = OtpAlgorithm.SHA1,
        digits: Int = 6,
        type: OtpType = OtpType.TOTP,
        counter: Long = 0,
    ) = OtpAccount(
        issuer = issuer,
        accountName = name,
        secret = secret,
        algorithm = algorithm,
        digits = digits,
        period = 30,
        counter = counter,
        type = type,
    )

    @Test
    fun `single account round-trips all fields`() {
        val original = account(
            issuer = "阿里云",
            name = "用户@example.com",
            algorithm = OtpAlgorithm.SHA256,
            digits = 8,
        )
        val uris = exporter.exportBatches(listOf(original), batchId = 42)
        assertEquals(1, uris.size)
        assertTrue(uris[0].startsWith("otpauth-migration://offline?data="))

        val outcome = importer.parse(uris[0].toByteArray(), password = null)
        assertTrue("expected Success but was $outcome", outcome is ImportOutcome.Success)
        val parsed = (outcome as ImportOutcome.Success).accounts.single()
        assertEquals(original.issuer, parsed.issuer)
        assertEquals(original.accountName, parsed.accountName)
        assertEquals(original.secret, parsed.secret)
        assertEquals(original.algorithm, parsed.algorithm)
        assertEquals(original.digits, parsed.digits)
        assertEquals(original.type, parsed.type)
    }

    @Test
    fun `hotp counter survives the round trip`() {
        val original = account(type = OtpType.HOTP, counter = 1234)
        val uris = exporter.exportBatches(listOf(original), batchId = 7)
        val outcome = importer.parse(uris.single().toByteArray(), password = null)
        val parsed = (outcome as ImportOutcome.Success).accounts.single()
        assertEquals(OtpType.HOTP, parsed.type)
        assertEquals(1234L, parsed.counter)
    }

    @Test
    fun `sha512 and eight digits map to the right enum codes`() {
        val original = account(algorithm = OtpAlgorithm.SHA512, digits = 8)
        val parsed = importer.parse(
            exporter.exportBatches(listOf(original), batchId = 1).single().toByteArray(),
            password = null,
        )
        val acc = (parsed as ImportOutcome.Success).accounts.single()
        assertEquals(OtpAlgorithm.SHA512, acc.algorithm)
        assertEquals(8, acc.digits)
    }

    @Test
    fun `accounts are chunked into batches with correct metadata`() {
        val accounts = (1..25).map { i ->
            account(name = "user$i@example.com", secret = "JBSWY3DPEHPK3PXP")
        }
        val uris = exporter.exportBatches(accounts, maxPerBatch = 10, batchId = 99)
        assertEquals(3, uris.size)
        uris.forEachIndexed { index, uri ->
            val info = importer.peekBatch(uri)
            assertNotNull(info)
            assertEquals(3, info!!.batchSize)
            assertEquals(index, info.batchIndex)
            assertEquals(99, info.batchId)
        }
        // The whole set round-trips when joined like a completed scan session.
        val outcome = importer.parse(uris.joinToString("\n").toByteArray(), password = null)
        assertEquals(25, (outcome as ImportOutcome.Success).accounts.size)
    }

    @Test
    fun `batch id is shared across pages and random by default`() {
        val accounts = (1..12).map { account(name = "u$it@x.com") }
        val uris = exporter.exportBatches(accounts, maxPerBatch = 10)
        val ids = uris.map { importer.peekBatch(it)!!.batchId }.toSet()
        assertEquals(1, ids.size)
        assertTrue(ids.single() >= 0)
    }

    @Test
    fun `empty input yields no uris`() {
        assertTrue(exporter.exportBatches(emptyList()).isEmpty())
    }

    @Test
    fun `invalid base32 secret fails loudly instead of dropping the account`() {
        val bad = account(name = "broken@example.com", secret = "not!base32!")
        try {
            exporter.exportBatches(listOf(bad))
            fail("expected InvalidSecretException")
        } catch (e: OtpAuthMigrationExporter.InvalidSecretException) {
            assertTrue(e.accountLabel.contains("broken@example.com"))
        }
    }

    @Test
    fun `exported uri is accepted by the real batch fixtures parser path`() {
        // Mirror of the importer's happy path: a multi-line payload parses as one session.
        val accounts = listOf(
            account(issuer = "Google", name = "a@gmail.com", secret = "JBSWY3DPEHPK3PXP"),
            account(issuer = "华为", name = "w10_01", secret = "JBSWY3DPEHPK3PXQ"),
        )
        val uri = exporter.exportBatches(accounts, batchId = 5).single()
        assertTrue(importer.canHandle(uri.toByteArray()))
        val outcome = importer.parse(uri.toByteArray(), password = null)
        val parsed = (outcome as ImportOutcome.Success).accounts
        assertEquals(2, parsed.size)
        assertEquals("华为", parsed[1].issuer)
    }
}

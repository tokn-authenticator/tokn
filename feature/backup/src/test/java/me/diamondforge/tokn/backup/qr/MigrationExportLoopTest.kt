package me.diamondforge.tokn.backup.qr

import me.diamondforge.tokn.domain.model.OtpAccount
import me.diamondforge.tokn.domain.model.OtpAlgorithm
import me.diamondforge.tokn.domain.model.OtpType
import me.diamondforge.tokn.importer.ImportOutcome
import me.diamondforge.tokn.importer.otpauth.OtpAuthMigrationExporter
import me.diamondforge.tokn.importer.otpauth.OtpAuthMigrationImporter
import me.diamondforge.tokn.ui.qr.QrRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Full-loop test of the QR export feature: accounts → export URIs → rendered QR bitmaps
 * (the same [QrRenderer] the screen uses) → ZXing decode of those pixels (the same
 * [decodeQrFromBitmap] pipeline the migration scanner uses) → import. Proves a code shown
 * on our screen is scannable and re-importable end to end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationExportLoopTest {

    @Test
    fun `rendered export QR scans back into the same accounts`() {
        val accounts = listOf(
            OtpAccount(
                issuer = "Google", accountName = "user@gmail.com",
                secret = "JBSWY3DPEHPK3PXP", algorithm = OtpAlgorithm.SHA1,
                digits = 6, period = 30, counter = 0, type = OtpType.TOTP,
            ),
            OtpAccount(
                issuer = "阿里云", accountName = "传兴科技有限公司",
                secret = "JBSWY3DPEHPK3PXQ", algorithm = OtpAlgorithm.SHA256,
                digits = 8, period = 30, counter = 0, type = OtpType.TOTP,
            ),
        )
        val uris = OtpAuthMigrationExporter().exportBatches(accounts, maxPerBatch = 1, batchId = 7)
        assertEquals(2, uris.size)

        val importer = OtpAuthMigrationImporter()
        val session = MigrationScanSession(importer::peekBatch)
        for (uri in uris) {
            val bitmap = QrRenderer.render(uri, 1024)
            val decoded = decodeQrFromBitmap(bitmap)
            bitmap.recycle()
            assertNotNull("rendered QR failed to decode", decoded)
            assertEquals(uri, decoded)
            assertTrue(session.onScanned(decoded!!) is ScanEvent.Accepted)
        }
        assertTrue(session.state.isComplete)

        val outcome = importer.parse(session.joinedPayload().toByteArray(), password = null)
        assertTrue("expected Success but was $outcome", outcome is ImportOutcome.Success)
        val parsed = (outcome as ImportOutcome.Success).accounts
        assertEquals(accounts.size, parsed.size)
        accounts.forEachIndexed { i, original ->
            assertEquals(original.issuer, parsed[i].issuer)
            assertEquals(original.accountName, parsed[i].accountName)
            assertEquals(original.secret, parsed[i].secret)
            assertEquals(original.algorithm, parsed[i].algorithm)
            assertEquals(original.digits, parsed[i].digits)
        }
    }
}

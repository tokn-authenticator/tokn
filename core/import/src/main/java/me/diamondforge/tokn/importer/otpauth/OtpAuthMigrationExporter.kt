package me.diamondforge.tokn.importer.otpauth

import android.net.Uri
import android.util.Base64
import me.diamondforge.tokn.domain.model.OtpAccount
import me.diamondforge.tokn.domain.model.OtpAlgorithm
import me.diamondforge.tokn.domain.model.OtpType
import java.security.SecureRandom
import javax.inject.Inject

/**
 * Exports accounts as Google Authenticator "Transfer accounts" QR codes:
 * one or more `otpauth-migration://offline?data=<base64 protobuf>` URIs, each rendered as
 * a single QR. Any app that imports Google Authenticator exports (Google Authenticator,
 * 2FAS, and other compatible apps) can scan these to bulk-import the accounts.
 *
 * This is the exact inverse of [OtpAuthMigrationImporter]; the wire schema is documented
 * there. Accounts whose secret is not valid Base32 cannot be represented in this format
 * and cause an [InvalidSecretException] naming the offending account, so nothing is
 * silently dropped from the export.
 */
class OtpAuthMigrationExporter @Inject constructor() {

    class InvalidSecretException(val accountLabel: String) : Exception(accountLabel)

    /**
     * Splits [accounts] into QR-sized batches and returns one migration URI per batch.
     * Google Authenticator itself packs roughly ten accounts per QR; we follow that so the
     * resulting codes stay comfortably scannable. All URIs share one random batch id, like
     * Google's own export, so importers can group the pages of one export session.
     */
    fun exportBatches(
        accounts: List<OtpAccount>,
        maxPerBatch: Int = DEFAULT_ACCOUNTS_PER_BATCH,
        batchId: Int = newBatchId(),
    ): List<String> {
        require(maxPerBatch > 0) { "maxPerBatch must be positive" }
        if (accounts.isEmpty()) return emptyList()
        val chunks = accounts.chunked(maxPerBatch)
        return chunks.mapIndexed { index, chunk ->
            buildUri(chunk, batchIndex = index, batchSize = chunks.size, batchId = batchId)
        }
    }

    private fun buildUri(
        accounts: List<OtpAccount>,
        batchIndex: Int,
        batchSize: Int,
        batchId: Int,
    ): String {
        val payload = ProtoWriter()
        for (account in accounts) {
            payload.messageField(FIELD_OTP_PARAMETERS, encodeOtpParameters(account))
        }
        payload
            .varintField(FIELD_VERSION, VERSION.toLong())
            .varintField(FIELD_BATCH_SIZE, batchSize.toLong())
            .varintField(FIELD_BATCH_INDEX, batchIndex.toLong())
            .varintField(FIELD_BATCH_ID, batchId.toLong())
        val data = Base64.encodeToString(payload.toByteArray(), Base64.NO_WRAP)
        return "otpauth-migration://offline?data=" + Uri.encode(data)
    }

    private fun encodeOtpParameters(account: OtpAccount): ByteArray {
        val secretBytes = runCatching { Base32.decode(account.secret) }.getOrElse {
            throw InvalidSecretException(account.label())
        }
        if (secretBytes.isEmpty()) throw InvalidSecretException(account.label())
        return ProtoWriter()
            .bytesField(1, secretBytes)
            .stringField(2, account.accountName)
            .stringField(3, account.issuer)
            .varintField(4, algorithmCode(account.algorithm))
            .varintField(5, digitsCode(account.digits))
            .varintField(6, typeCode(account.type))
            .varintField(7, account.counter)
            .toByteArray()
    }

    private fun OtpAccount.label(): String =
        listOf(issuer, accountName).filter { it.isNotBlank() }.joinToString(": ").ifBlank { "?" }

    private fun algorithmCode(algorithm: OtpAlgorithm): Long = when (algorithm) {
        OtpAlgorithm.SHA1 -> 1
        OtpAlgorithm.SHA256 -> 2
        OtpAlgorithm.SHA512 -> 3
    }

    private fun digitsCode(digits: Int): Long = if (digits == 8) 2 else 1

    private fun typeCode(type: OtpType): Long = when (type) {
        OtpType.HOTP -> 1
        OtpType.TOTP -> 2
    }

    companion object {
        const val DEFAULT_ACCOUNTS_PER_BATCH = 10

        private const val FIELD_OTP_PARAMETERS = 1
        private const val FIELD_VERSION = 2
        private const val FIELD_BATCH_SIZE = 3
        private const val FIELD_BATCH_INDEX = 4
        private const val FIELD_BATCH_ID = 5
        private const val VERSION = 1

        /** Positive random batch id, matching the range Google Authenticator emits. */
        internal fun newBatchId(): Int = SecureRandom().nextInt() and Int.MAX_VALUE
    }
}

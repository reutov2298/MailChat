package ru.mailchat.ut.core

import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferPriority
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.api.UtLimits
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Small file-backed Outbox for the first UT foundation increment.
 *
 * Each transfer is stored in its own versioned binary record. A temporary file
 * is fsynced and atomically renamed, so a process death cannot expose a partial
 * record as a valid queue entry. Payloads are opaque MC bytes.
 *
 * A Room/SQLite implementation can replace this store later without changing
 * UtClient or the adapter contract.
 */
class FileUtOutboxStore(
    private val directory: File
) : UtOutboxStore {

    companion object {
        private const val MAGIC = 0x55544F42 // "UTOB"
        private const val SCHEMA_VERSION = 3
        private const val MIN_SUPPORTED_SCHEMA_VERSION = 2
        private const val MAX_PRESENTATION_TEXT_BYTES = 1_500_000
        const val MAX_PAYLOAD_BYTES = UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES
        private const val MAX_STRING_BYTES = 4096
        private val TERMINAL_STATES = setOf(
            TransferState.COMPLETED,
            TransferState.FAILED,
            TransferState.EXPIRED,
            TransferState.CANCELLED
        )
    }

    private val lock = Any()

    init {
        require(directory.exists() || directory.mkdirs()) {
            "Cannot create UT Outbox directory"
        }
        require(directory.isDirectory) {
            "UT Outbox path is not a directory"
        }
    }

    override fun enqueue(transfer: StoredTransfer): EnqueueResult = synchronized(lock) {
        validate(transfer)
        val target = fileFor(transfer.request.transferId)
        if (target.exists()) {
            val existing = readRecord(target)
            check(sameRequest(existing.request, transfer.request)) {
                "UT transfer ID collision: ${transfer.request.transferId}"
            }
            return@synchronized EnqueueResult.ALREADY_EXISTS
        }
        writeRecord(target, transfer)
        EnqueueResult.INSERTED
    }

    override fun get(transferId: TransferId): StoredTransfer? = synchronized(lock) {
        val file = fileFor(transferId)
        if (!file.isFile) null else readRecord(file)
    }

    override fun update(transfer: StoredTransfer): Boolean = synchronized(lock) {
        validate(transfer)
        val target = fileFor(transfer.request.transferId)
        if (!target.isFile) return@synchronized false
        writeRecord(target, transfer)
        true
    }

    override fun listPending(limit: Int): List<StoredTransfer> = synchronized(lock) {
        require(limit >= 0) { "limit cannot be negative" }
        if (limit == 0) return@synchronized emptyList()
        val files = directory.listFiles { file ->
            file.isFile && file.name.endsWith(".utx")
        } ?: return@synchronized emptyList()

        files.map(::readRecord)
            .filter { it.state !in TERMINAL_STATES }
            .sortedWith(
                compareByDescending<StoredTransfer> { it.request.priority.ordinal }
                    .thenBy { it.request.createdAtMs }
            )
            .take(limit)
    }

    override fun count(): Int = synchronized(lock) {
        directory.listFiles { file ->
            file.isFile && file.name.endsWith(".utx")
        }?.size ?: 0
    }

    override fun delete(transferId: TransferId): Boolean = synchronized(lock) {
        val file = fileFor(transferId)
        !file.exists() || file.delete()
    }

    private fun validate(transfer: StoredTransfer) {
        val request = transfer.request
        require(request.recipientNodeId.isNotBlank() && request.recipientNodeId.length <= 256) {
            "Invalid recipient node ID"
        }
        require(request.payload.isNotEmpty()) { "UT payload cannot be empty" }
        require(request.payload.size <= MAX_PAYLOAD_BYTES) { "UT payload exceeds Outbox limit" }
        request.presentationText?.let {
            require(it.toByteArray(StandardCharsets.UTF_8).size <= MAX_PRESENTATION_TEXT_BYTES) {
                "UT presentation text exceeds Outbox limit"
            }
        }
        require(request.createdAtMs > 0L && request.expiresAtMs > request.createdAtMs) {
            "Invalid UT transfer timestamps"
        }
        require(transfer.attemptCount >= 0) { "Invalid UT attempt count" }
        require(transfer.updatedAtMs > 0L) { "Invalid UT update timestamp" }
        transfer.nextAttemptAtMs?.let { require(it > 0L) { "Invalid UT retry timestamp" } }
        require(transfer.acceptedAdapterIds.size <= 16) { "Too many accepted UT adapters" }
        require(transfer.acceptedAdapterIds.distinct().size == transfer.acceptedAdapterIds.size) {
            "Duplicate accepted UT adapter IDs"
        }
        if (request.policy == DeliveryPolicy.SINGLE) {
            require(!request.preferredAdapterId.isNullOrBlank()) {
                "SINGLE delivery policy requires preferredAdapterId"
            }
        }
    }

    private fun sameRequest(first: OutboundTransfer, second: OutboundTransfer): Boolean =
        first.transferId == second.transferId &&
            first.recipientNodeId == second.recipientNodeId &&
            first.payload.contentEquals(second.payload) &&
            first.createdAtMs == second.createdAtMs &&
            first.expiresAtMs == second.expiresAtMs &&
            first.priority == second.priority &&
            first.policy == second.policy &&
            first.preferredAdapterId == second.preferredAdapterId &&
            first.presentationText == second.presentationText

    private fun fileFor(id: TransferId): File = File(directory, "${id.value}.utx")

    private fun writeRecord(target: File, record: StoredTransfer) {
        val temporary = File(directory, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { raw ->
                val output = DataOutputStream(BufferedOutputStream(raw))
                output.writeInt(MAGIC)
                output.writeInt(SCHEMA_VERSION)

                val request = record.request
                output.writeString(request.transferId.value)
                output.writeString(request.recipientNodeId)
                output.writeLong(request.createdAtMs)
                output.writeLong(request.expiresAtMs)
                output.writeString(request.priority.name)
                output.writeString(request.policy.name)
                output.writeNullableString(request.preferredAdapterId)
                val presentationBytes = request.presentationText?.toByteArray(StandardCharsets.UTF_8)
                output.writeBoolean(presentationBytes != null)
                if (presentationBytes != null) {
                    require(presentationBytes.size <= MAX_PRESENTATION_TEXT_BYTES) {
                        "UT presentation text exceeds Outbox limit"
                    }
                    output.writeInt(presentationBytes.size)
                    output.write(presentationBytes)
                }
                output.writeInt(request.payload.size)
                output.write(request.payload)

                output.writeString(record.state.name)
                output.writeInt(record.attemptCount)
                output.writeLong(record.updatedAtMs)
                output.writeNullableString(record.selectedAdapterId)
                output.writeBoolean(record.nextAttemptAtMs != null)
                record.nextAttemptAtMs?.let(output::writeLong)
                require(record.acceptedAdapterIds.size <= 16) { "Too many accepted UT adapters" }
                output.writeInt(record.acceptedAdapterIds.size)
                record.acceptedAdapterIds.forEach { adapterId -> output.writeString(adapterId) }

                val error = record.lastError
                output.writeBoolean(error != null)
                if (error != null) {
                    output.writeString(error.code.name)
                    output.writeString(error.message)
                    output.writeBoolean(error.retryAfterMs != null)
                    error.retryAfterMs?.let(output::writeLong)
                }

                output.flush()
                raw.fd.sync()
                output.close()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun readRecord(file: File): StoredTransfer {
        try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                if (input.readInt() != MAGIC) throw IOException("Invalid UT Outbox magic")
                val schemaVersion = input.readInt()
                if (schemaVersion !in MIN_SUPPORTED_SCHEMA_VERSION..SCHEMA_VERSION) {
                    throw IOException("Unsupported UT Outbox schema")
                }

                val transferId = TransferId(input.readString())
                val recipientNodeId = input.readString()
                val createdAtMs = input.readLong()
                val expiresAtMs = input.readLong()
                val priority = enumValue<TransferPriority>(input.readString())
                val policy = enumValue<DeliveryPolicy>(input.readString())
                val preferredAdapterId = input.readNullableString()
                val presentationText = if (schemaVersion >= 3 && input.readBoolean()) {
                    val size = input.readInt()
                    if (size !in 0..MAX_PRESENTATION_TEXT_BYTES) {
                        throw IOException("Invalid UT presentation text length")
                    }
                    val bytes = ByteArray(size)
                    input.readFully(bytes)
                    String(bytes, StandardCharsets.UTF_8).also { decoded ->
                        if (!decoded.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes)) {
                            throw IOException("UT presentation text is not valid UTF-8")
                        }
                    }
                } else null

                val payloadSize = input.readInt()
                if (payloadSize !in 1..MAX_PAYLOAD_BYTES) {
                    throw IOException("Invalid UT Outbox payload length")
                }
                val payload = ByteArray(payloadSize)
                input.readFully(payload)

                val state = enumValue<TransferState>(input.readString())
                val attemptCount = input.readInt()
                val updatedAtMs = input.readLong()
                val selectedAdapterId = input.readNullableString()
                val nextAttemptAtMs = if (input.readBoolean()) input.readLong() else null
                val acceptedAdapterCount = input.readInt()
                if (acceptedAdapterCount !in 0..16) throw IOException("Invalid accepted adapter count")
                val acceptedAdapterIds = List(acceptedAdapterCount) { input.readString() }

                val lastError = if (input.readBoolean()) {
                    val code = enumValue<TransportErrorCode>(input.readString())
                    val message = input.readString()
                    val retryAfterMs = if (input.readBoolean()) input.readLong() else null
                    TransportError(code, message, retryAfterMs)
                } else {
                    null
                }

                if (input.read() != -1) throw IOException("Unexpected trailing UT Outbox data")

                return StoredTransfer(
                    request = OutboundTransfer(
                        transferId = transferId,
                        recipientNodeId = recipientNodeId,
                        payload = payload,
                        createdAtMs = createdAtMs,
                        expiresAtMs = expiresAtMs,
                        priority = priority,
                        policy = policy,
                        preferredAdapterId = preferredAdapterId,
                        presentationText = presentationText
                    ),
                    state = state,
                    attemptCount = attemptCount,
                    updatedAtMs = updatedAtMs,
                    selectedAdapterId = selectedAdapterId,
                    lastError = lastError,
                    nextAttemptAtMs = nextAttemptAtMs,
                    acceptedAdapterIds = acceptedAdapterIds
                ).also(::validate)
            }
        } catch (error: Exception) {
            throw IOException("Cannot read UT Outbox record ${file.name}", error)
        }
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String): T =
        try {
            enumValueOf<T>(value)
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid UT Outbox enum value: $value", error)
        }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_STRING_BYTES) { "UT Outbox string is too long" }
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.writeNullableString(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeString(value)
    }

    private fun DataInputStream.readString(): String {
        val size = readInt()
        if (size !in 0..MAX_STRING_BYTES) throw IOException("Invalid UT Outbox string length")
        val bytes = ByteArray(size)
        readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun DataInputStream.readNullableString(): String? =
        if (readBoolean()) readString() else null
}

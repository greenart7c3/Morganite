package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.COPY_BUFFER_SIZE
import com.greenart7c3.morganite.SizeLimitExceededException
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.models.BlobDescriptor
import com.greenart7c3.morganite.toHex
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.tika.Tika
import org.apache.tika.mime.MimeTypes
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

private const val STORAGE_TAG = "BlossomServer"
private const val HEADER_REASON = "X-Reason"
private const val BODY_READ_BUFFER_SIZE = 8 * 1024

internal class ReceivedBlob(val file: File, val hash: String, val size: Long)

internal class StoreOutcome(val created: Boolean, val entity: UploadEntity)

internal suspend fun ApplicationCall.respondBlossomError(status: HttpStatusCode, reason: String) {
    MorganiteLog.d(STORAGE_TAG, "Responding $status ($reason) to ${request.path()}")
    response.headers.appendIfAbsent(HEADER_REASON, reason)
    respond(status, reason)
}

internal suspend fun readBoundedBodyBytes(call: ApplicationCall, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    call.receiveChannel().toInputStream().use { input ->
        val buffer = ByteArray(BODY_READ_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (out.size() + read > maxBytes) throw SizeLimitExceededException(maxBytes)
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

internal suspend fun readBoundedBodyText(call: ApplicationCall, maxBytes: Long): String = readBoundedBodyBytes(call, maxBytes).toString(Charsets.UTF_8)

internal class BlossomStorage(
    private val uploadStore: UploadStore,
    private val database: BlossomDatabase,
    private val settingsStore: SettingsStore,
) {
    private val dao get() = database.uploadDao()
    private val tika = Tika()

    suspend fun receiveBlob(
        call: ApplicationCall,
        expectedHash: String?,
        conflictReason: String,
    ): ReceivedBlob? {
        val declaredLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (declaredLength != null && !uploadStore.hasSpaceFor(declaredLength)) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return null
        }

        val tempFile = File.createTempFile("upload-", ".tmp")
        val received = readStreamedUpload(call, tempFile) ?: return null
        if (expectedHash != null && expectedHash != received.hash) {
            tempFile.delete()
            MorganiteLog.w(STORAGE_TAG, "Upload expected $expectedHash but hashed to ${received.hash}")
            call.respondBlossomError(HttpStatusCode.Conflict, conflictReason)
            return null
        }
        return received
    }

    suspend fun store(
        tempFile: File,
        hash: String,
        size: Long,
        type: String,
        pubkey: String,
    ): StoreOutcome {
        val created = uploadStore.put(tempFile, hash)
        val recordedType = if (created) type else dao.get(hash)?.type ?: type
        val outcome = recordOwner(hash, pubkey, size, recordedType, created)
        MorganiteLog.d(STORAGE_TAG, "Stored $hash ($size bytes, ${outcome.entity.type}) for $pubkey, created: $created")
        return outcome
    }

    suspend fun recordOwner(
        hash: String,
        pubkey: String,
        size: Long,
        type: String,
        created: Boolean,
    ): StoreOutcome {
        val existing = dao.getOwned(hash, pubkey)
        val entity = existing ?: UploadEntity(
            sha256 = hash,
            pubkey = pubkey,
            size = size,
            type = type,
            uploaded = System.currentTimeMillis() / 1000,
        ).also { dao.insertUploadIfAbsent(it) }
        return StoreOutcome(created, entity)
    }

    suspend fun existingType(hash: String, file: File): String = dao.get(hash)?.type ?: detectMimeType(file)

    suspend fun respondStored(call: ApplicationCall, outcome: StoreOutcome) {
        val entity = outcome.entity
        val descriptor = describe(entity.sha256, entity.size, entity.type, entity.uploaded, call.request.header(HttpHeaders.Host))
        val status = if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK
        call.respondText(descriptor.toJson(), ContentType.Application.Json, status)
    }

    fun resolveMimeType(call: ApplicationCall, file: File): String = declaredMimeType(call.request.header(HttpHeaders.ContentType)) ?: detectMimeType(file)

    fun detectMimeType(file: File): String = runCatching { tika.detect(file) }.getOrDefault(ContentType.Application.OctetStream.toString())

    suspend fun servedMimeType(hash: String, file: File): String {
        val recorded = if (uploadStore.get(hash) != null) dao.get(hash)?.type else null
        return declaredMimeType(recorded) ?: detectMimeType(file)
    }

    fun describe(hash: String, size: Long, type: String, uploaded: Long, host: String?): BlobDescriptor = BlobDescriptor(
        url = blobUrl(hash, type, host),
        sha256 = hash,
        size = size,
        type = type,
        uploaded = uploaded,
    )

    fun urlFor(hash: String, type: String): String = blobUrl(hash, type, localIpv4Address()?.let { "$it:$BLOSSOM_SERVER_PORT" })

    private suspend fun readStreamedUpload(call: ApplicationCall, tempFile: File): ReceivedBlob? = try {
        val (hash, size) = withContext(Dispatchers.IO) {
            readBodyAndHash(call, tempFile, uploadStore.availableBytes())
        }
        ReceivedBlob(tempFile, hash, size)
    } catch (_: SizeLimitExceededException) {
        tempFile.delete()
        call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
        null
    } catch (e: Exception) {
        tempFile.delete()
        MorganiteLog.e(STORAGE_TAG, "Could not read the uploaded body", e)
        call.respondBlossomError(HttpStatusCode.BadRequest, "Could not read the request body")
        null
    }

    private fun blobUrl(hash: String, type: String, host: String?): String {
        val configured = settingsStore.settings.value.publicBaseUrl.trim().trimEnd('/')
        val base = configured.ifBlank { "http://" + (host ?: "localhost:$BLOSSOM_SERVER_PORT") }
        return "$base/$hash${extensionFor(type)}"
    }

    private fun extensionFor(type: String): String = runCatching {
        MimeTypes.getDefaultMimeTypes().forName(type).extension
    }.getOrNull().orEmpty().ifEmpty { ".bin" }

    private suspend fun readBodyAndHash(
        call: ApplicationCall,
        tempFile: File,
        maxBytes: Long,
    ): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        call.receiveChannel().toInputStream().use { input ->
            tempFile.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (size + read > maxBytes) throw SizeLimitExceededException(maxBytes)
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    size += read
                }
            }
        }
        return digest.digest().toHex() to size
    }
}

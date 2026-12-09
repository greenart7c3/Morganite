package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.SizeLimitExceededException
import com.greenart7c3.morganite.logs.MorganiteLog
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val REPORT_TAG = "BlossomServer"
private const val REPORT_KIND = 1984
private const val MAX_REPORT_BYTES = 64L * 1024L
private const val MAX_REPORTS_PER_BLOB = 100
private val REPORT_HEX_HASH = Regex("^[0-9a-f]{64}$")

internal class BlossomReportHandler(
    private val uploadStore: UploadStore,
    private val reportDao: ReportDao,
) {
    suspend fun handleReport(call: ApplicationCall) {
        val body = readReportBody(call) ?: return
        val event = verifyReportEvent(call, body) ?: return
        val reportedTags = extractReportedBlobTags(call, event) ?: return
        val recorded = persistReports(event, body, reportedTags)
        MorganiteLog.w(REPORT_TAG, "Received report from ${event.pubKey} about ${reportedTags.size} blob(s), recorded $recorded")
        call.respondText("", status = HttpStatusCode.OK)
    }

    private suspend fun readReportBody(call: ApplicationCall): String? {
        val declaredLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (declaredLength != null && declaredLength > MAX_REPORT_BYTES) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Report is larger than $MAX_REPORT_BYTES bytes")
            return null
        }
        return try {
            withContext(Dispatchers.IO) { readBoundedBodyText(call, MAX_REPORT_BYTES) }
        } catch (_: SizeLimitExceededException) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Report is larger than $MAX_REPORT_BYTES bytes")
            null
        }
    }

    private suspend fun verifyReportEvent(call: ApplicationCall, body: String): Event? {
        val event = runCatching { Event.fromJsonOrNull(body) }.getOrNull()
        val rejection = when {
            event == null -> HttpStatusCode.BadRequest to "Invalid report event"
            event.kind != REPORT_KIND -> HttpStatusCode.BadRequest to "Expected a kind $REPORT_KIND report event"
            !runCatching { event.verify() }.getOrDefault(false) -> HttpStatusCode.Unauthorized to "Invalid report signature"
            else -> null
        }
        if (rejection != null) {
            call.respondBlossomError(rejection.first, rejection.second)
            return null
        }
        return event
    }

    private suspend fun extractReportedBlobTags(call: ApplicationCall, event: Event): List<Array<String>>? {
        val xTags = event.tags.filter { it.size > 1 && it[0] == "x" }
        if (xTags.isEmpty()) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Report has no x tag")
            return null
        }
        val reported = xTags
            .filter { REPORT_HEX_HASH.matches(it[1]) && uploadStore.exists(it[1]) }
            .distinctBy { it[1] }
        if (reported.isEmpty()) {
            call.respondBlossomError(HttpStatusCode.NotFound, "None of the reported blobs are stored on this server")
            return null
        }
        return reported
    }

    private suspend fun persistReports(
        event: Event,
        body: String,
        reported: List<Array<String>>,
    ): Int {
        var recorded = 0
        for (tag in reported) {
            val hash = tag[1]
            reportDao.deleteReportsBy(hash, event.pubKey)
            if (reportDao.reportCount(hash) >= MAX_REPORTS_PER_BLOB) continue
            reportDao.insertReport(
                ReportEntity(
                    id = event.id,
                    sha256 = hash,
                    reporterPubkey = event.pubKey,
                    reportType = tag.getOrNull(2) ?: "other",
                    content = event.content,
                    createdAt = event.createdAt,
                    eventJson = body,
                ),
            )
            recorded++
        }
        return recorded
    }
}

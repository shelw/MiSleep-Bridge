package com.misleep.bridge.core.util

import com.misleep.bridge.core.model.SleepSession
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object Fingerprints {
    /**
     * Fingerprint of the health-relevant content only. updatedAt and metadata
     * are intentionally excluded so a re-export does not look like a changed
     * Health Connect record.
     */
    fun contentFingerprint(session: SleepSession): String {
        val canonical = StringBuilder()
        field(canonical, session.source)
        field(canonical, session.start.toString())
        field(canonical, session.end.toString())
        field(canonical, session.startZoneOffset.id)
        field(canonical, session.endZoneOffset.id)
        field(canonical, session.title)
        field(canonical, session.notes)

        val sortedStages = session.stages.sortedWith(
            compareBy<com.misleep.bridge.core.model.SleepStage> { it.start }
                .thenBy { it.end }
        )
        field(canonical, sortedStages.size.toString())
        for (stage in sortedStages) {
            field(canonical, stage.start.toString())
            field(canonical, stage.end.toString())
            field(canonical, stage.type.name)
        }
        return sha256Hex(canonical.toString())
    }

    /**
     * Stable identity for sync-state lookup. Sessions with a source record ID
     * keep the same key even when their content changes; sessions without an
     * ID fall back to content identity.
     */
    fun recordKey(session: SleepSession, fingerprint: String = contentFingerprint(session)): String {
        val sourceId = session.sourceRecordId?.takeIf { it.isNotBlank() }
        return if (sourceId != null) {
            "id:${session.source.length}:${session.source}:$sourceId"
        } else {
            "fp:$fingerprint"
        }
    }

    /**
     * The clientRecordId intended for Health Connect metadata.
     * When a source record ID exists it stays stable across content updates,
     * allowing version-based updates instead of duplicates.
     */
    fun clientRecordId(
        session: SleepSession,
        fingerprint: String = contentFingerprint(session)
    ): String {
        val identity = StringBuilder()
        field(identity, session.source)
        field(identity, session.sourceRecordId?.takeIf { it.isNotBlank() } ?: fingerprint)
        return "msb-" + sha256Hex(identity.toString()).take(32)
    }

    fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun field(builder: StringBuilder, value: String?) {
        if (value == null) {
            builder.append("-1:|")
        } else {
            builder.append(value.length).append(':').append(value).append('|')
        }
    }
}

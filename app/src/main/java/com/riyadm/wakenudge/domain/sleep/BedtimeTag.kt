package com.riyadm.wakenudge.domain.sleep

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The secret a bedtime tag carries and this phone keeps. The activity that a tag opens is exported, so any app can send it
 * the same intent; only a matching token may lead to the microphone. It never prints itself, so it cannot end up in a log.
 */
class BedtimeToken private constructor(private val bytes: ByteArray) {
    /** Compares without giving away, by its timing, how much of a guess was right. */
    fun matches(other: BedtimeToken?): Boolean = other != null && MessageDigest.isEqual(bytes, other.bytes)

    fun toBytes(): ByteArray = bytes.copyOf()

    fun toHex(): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    override fun toString() = "BedtimeToken(hidden)"

    companion object {
        const val SIZE = 16

        fun random(random: SecureRandom = SecureRandom()): BedtimeToken = BedtimeToken(ByteArray(SIZE).also(random::nextBytes))

        fun of(bytes: ByteArray): BedtimeToken? = if (bytes.size == SIZE) BedtimeToken(bytes.copyOf()) else null

        fun fromHex(hex: String?): BedtimeToken? {
            if (hex == null || hex.length != SIZE * 2 || hex.any { Character.digit(it, 16) < 0 }) return null
            return of(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }
    }
}

/** One NDEF record as plain data, so what goes on a tag can be tested without Android. */
class TagRecord(val tnf: Int, val type: ByteArray, val payload: ByteArray, val id: ByteArray = ByteArray(0)) {
    /** Bytes this record takes on the tag: the header, the lengths, then type, id and payload. */
    val byteSize: Int
        get() = 2 + (if (payload.size < 256) 1 else 4) + (if (id.isEmpty()) 0 else 1) + type.size + id.size + payload.size

    val isEmpty: Boolean get() = tnf == TNF_EMPTY

    companion object {
        const val TNF_EMPTY = 0
        const val TNF_EXTERNAL = 4
    }
}

/** What WakeNudge writes on a bedtime tag, and how it finds it again. [packageName] keeps a debug build's tags its own. */
class BedtimeTagFormat(private val packageName: String) {
    private val type = "$packageName$TYPE_SUFFIX"

    private fun tokenRecord(token: BedtimeToken) =
        TagRecord(TagRecord.TNF_EXTERNAL, type.toByteArray(Charsets.US_ASCII), byteArrayOf(VERSION) + token.toBytes())

    /** Names the app that handles the tag: Android then asks nobody else, so no other app is handed the token. */
    private val applicationRecord =
        TagRecord(TagRecord.TNF_EXTERNAL, "android.com:pkg".toByteArray(Charsets.US_ASCII), packageName.toByteArray(Charsets.UTF_8))

    /** Everything, the token first: Android picks the app by the first record. */
    fun full(token: BedtimeToken): List<TagRecord> = listOf(tokenRecord(token), applicationRecord)

    /** The records for a tag that holds [capacity] bytes. The smallest tags get the token alone; null when even that is too much. */
    fun fitting(token: BedtimeToken, capacity: Int): List<TagRecord>? =
        listOf(full(token), listOf(tokenRecord(token))).firstOrNull { records -> records.sumOf { it.byteSize } <= capacity }

    /** Whether any record is one of WakeNudge's, readable or not. */
    fun isBedtimeTag(records: List<TagRecord>): Boolean = records.any(::isOurs)

    /** The token on the tag, or null for anything else: other apps' records, a later version, garbage. */
    fun tokenIn(records: List<TagRecord>): BedtimeToken? = records.firstNotNullOfOrNull { r ->
        if (isOurs(r) && r.payload.size == 1 + BedtimeToken.SIZE && r.payload[0] == VERSION) BedtimeToken.of(r.payload.copyOfRange(1, r.payload.size)) else null
    }

    // The NFC Forum compares external types without regard to case, and Android writes them in lower case.
    private fun isOurs(r: TagRecord) = r.tnf == TagRecord.TNF_EXTERNAL && String(r.type, Charsets.US_ASCII).equals(type, ignoreCase = true)

    companion object {
        /** Also in the manifest, behind the application id. */
        const val TYPE_SUFFIX = ":sleep"
        private const val VERSION: Byte = 1
    }
}

/** What a touch of a bedtime tag leads to. There is deliberately no outcome that stops tracking. */
enum class BedtimeTagOutcome {
    /** An alarm or its screen is on: nothing opens, nothing starts. */
    LEAVE_THE_ALARM,
    /** Not this phone's token, or the tag was turned off: show the screen and say so. */
    NOT_SET_UP,
    ALREADY_TRACKING,
    /** The next ring is minutes away and the phone was only put back down. */
    ALARM_SNOOZED,
    /** A night or an alarm ended minutes ago: the phone still lies on the tag, or was put back on it. */
    JUST_UP,
    /** Ask for what the Start button would ask for, then start. */
    ASK_THEN_START,
    START,
}

object BedtimeTagPolicy {
    /** The alarm comes first, whatever the tag says; then the token, before anything about this phone is given away. */
    fun decide(
        alarmOn: Boolean, tokenMatches: Boolean, tracking: Boolean, snoozed: Boolean, justUp: Boolean, permissionMissing: Boolean,
    ): BedtimeTagOutcome = when {
        alarmOn -> BedtimeTagOutcome.LEAVE_THE_ALARM
        !tokenMatches -> BedtimeTagOutcome.NOT_SET_UP
        tracking -> BedtimeTagOutcome.ALREADY_TRACKING
        snoozed -> BedtimeTagOutcome.ALARM_SNOOZED
        justUp -> BedtimeTagOutcome.JUST_UP
        permissionMissing -> BedtimeTagOutcome.ASK_THEN_START
        else -> BedtimeTagOutcome.START
    }

    /** How long after getting up a touch is taken for the phone lying on the tag and not for going to bed. */
    const val JUST_UP_MS = 15 * 60_000L

    /**
     * Whether the user got up only just now. Android reads a tag again when a phone that lies on it is unlocked, so in the
     * morning the touch that ended up here may be nobody's wish. [lastNight] is the last tracked night, from its start to
     * its end; one too short to be a night (somebody trying out the tag) does not count. [alarmEndedAt] is when the
     * user last ended an alarm. The Start button is not held back by any of this.
     */
    fun justUp(now: Long, lastNight: LongRange?, alarmEndedAt: Long?): Boolean {
        fun recent(at: Long) = now - at in 0 until JUST_UP_MS
        val nightEnd = lastNight?.takeIf { it.last - it.first >= SleepLimits.SHORT_SESSION_MS }?.last
        return listOfNotNull(nightEnd, alarmEndedAt).any(::recent)
    }
}

// ---- writing a tag -------------------------------------------------------------------------------------------------

/** The tag left the phone's field. */
class TagGoneException(cause: Throwable? = null) : IOException("tag gone", cause)

/** What is on a tag now. */
sealed interface TagContent {
    /** Empty for a blank tag. */
    data class Records(val records: List<TagRecord>) : TagContent
    /** Something that is not a valid NDEF message. */
    data object Unreadable : TagContent
}

/** One tag in the field. Every call may throw [TagGoneException] or another exception. */
interface TagPort {
    enum class Kind { NDEF, FORMATABLE, UNSUPPORTED }

    val kind: Kind
    val writable: Boolean
    /** The largest NDEF message it holds, in bytes. Not known before formatting. */
    val capacity: Int

    fun connect()
    fun read(): TagContent
    fun write(records: List<TagRecord>)
    fun format(records: List<TagRecord>)
    fun close()
}

enum class TagWriteResult {
    /** Written and read back, or it carried this phone's token already. */
    READY,
    /** Formatted and written. Android can read it back only after it was lifted and touched again. */
    TOUCH_AGAIN,
    /** Something else is on it; nothing was changed. */
    HAS_OTHER_CONTENT,
    /** A bedtime tag of another phone, or one from before it was turned off; nothing was changed. */
    HAS_OTHER_BEDTIME_TAG,
    READ_ONLY,
    TOO_SMALL,
    UNSUPPORTED,
    /** Pulled away too early. */
    LOST,
    FAILED,
}

/**
 * Setting up tags while the sheet is open: which token goes on them, and which tag the user agreed to overwrite. The
 * token stays the same over every retry, so a tag that was pulled away just after it was written is recognised next time.
 */
class BedtimeTagSetup(private val format: BedtimeTagFormat, private val token: BedtimeToken) {
    private var overwrite: ByteArray? = null

    /** The user said yes to replacing what is on the tag with this [uid]. */
    fun allowOverwrite(uid: ByteArray) {
        overwrite = uid.copyOf()
    }

    fun attempt(uid: ByteArray, port: TagPort): TagWriteResult {
        if (port.kind == TagPort.Kind.UNSUPPORTED) return TagWriteResult.UNSUPPORTED
        return try {
            port.connect()
            if (port.kind == TagPort.Kind.FORMATABLE) {
                port.format(format.full(token))
                TagWriteResult.TOUCH_AGAIN
            } else {
                write(uid, port)
            }
        } catch (_: TagGoneException) {
            TagWriteResult.LOST
        } catch (_: Exception) {
            TagWriteResult.FAILED
        } finally {
            runCatching { port.close() }
        }
    }

    private fun write(uid: ByteArray, port: TagPort): TagWriteResult {
        val now = port.read()
        if (carriesToken(now)) return TagWriteResult.READY
        if (!port.writable) return TagWriteResult.READ_ONLY
        val records = format.fitting(token, port.capacity) ?: return TagWriteResult.TOO_SMALL
        if (!uid.contentEquals(overwrite)) otherContent(now)?.let { return it }
        // From here on this tag may be left half written. Trying again on it must not ask about WakeNudge's own remains.
        allowOverwrite(uid)
        port.write(records)
        return if (carriesToken(port.read())) TagWriteResult.READY else TagWriteResult.FAILED
    }

    private fun carriesToken(content: TagContent) = content is TagContent.Records && token.matches(format.tokenIn(content.records))

    private fun otherContent(content: TagContent): TagWriteResult? = when {
        content !is TagContent.Records -> TagWriteResult.HAS_OTHER_CONTENT
        format.isBedtimeTag(content.records) -> TagWriteResult.HAS_OTHER_BEDTIME_TAG
        content.records.all { it.isEmpty } -> null
        else -> TagWriteResult.HAS_OTHER_CONTENT
    }
}

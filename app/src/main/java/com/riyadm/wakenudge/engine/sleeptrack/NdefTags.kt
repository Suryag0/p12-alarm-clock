package com.riyadm.wakenudge.engine.sleeptrack

import android.content.Intent
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import androidx.core.content.IntentCompat
import com.riyadm.wakenudge.domain.sleep.TagContent
import com.riyadm.wakenudge.domain.sleep.TagGoneException
import com.riyadm.wakenudge.domain.sleep.TagPort
import com.riyadm.wakenudge.domain.sleep.TagRecord
import java.io.IOException

private fun NdefRecord.toTagRecord() = TagRecord(tnf.toInt(), type, payload, id)

fun NdefMessage.toTagRecords(): List<TagRecord> = records.map { it.toTagRecord() }

fun List<TagRecord>.toNdefMessage(): NdefMessage =
    NdefMessage(map { NdefRecord(it.tnf.toShort(), it.type, it.id, it.payload) }.toTypedArray())

/**
 * The records an NFC intent carries, or none. Any app can send such an intent with anything in it, and reading an extra
 * that cannot be unparcelled throws.
 */
fun Intent?.tagRecords(): List<TagRecord> = runCatching {
    val intent = this ?: return emptyList()
    if (intent.action != NfcAdapter.ACTION_NDEF_DISCOVERED) return emptyList()
    val messages = IntentCompat.getParcelableArrayExtra(intent, NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
    (messages?.firstOrNull() as? NdefMessage)?.toTagRecords().orEmpty()
}.getOrDefault(emptyList())

/** A real tag, for [com.riyadm.wakenudge.domain.sleep.BedtimeTagSetup]. Blocking: not for the main thread. Never locks a tag. */
class NdefTagPort(tag: Tag) : TagPort {
    private val ndef: Ndef? = Ndef.get(tag)
    private val formatable: NdefFormatable? = if (ndef == null) NdefFormatable.get(tag) else null

    override val kind = when {
        ndef != null -> TagPort.Kind.NDEF
        formatable != null -> TagPort.Kind.FORMATABLE
        else -> TagPort.Kind.UNSUPPORTED
    }
    override val writable: Boolean get() = ndef?.isWritable == true
    override val capacity: Int get() = ndef?.maxSize ?: 0

    override fun connect() {
        talking {
            try {
                (ndef ?: formatable)?.connect()
            } catch (e: IOException) {
                throw TagGoneException(e)
            }
        }
    }

    override fun read(): TagContent = talking {
        try {
            TagContent.Records(checkNotNull(ndef).ndefMessage?.toTagRecords().orEmpty())
        } catch (_: FormatException) {
            TagContent.Unreadable
        }
    }

    override fun write(records: List<TagRecord>) = talking { checkNotNull(ndef).writeNdefMessage(records.toNdefMessage()) }

    override fun format(records: List<TagRecord>) = talking { checkNotNull(formatable).format(records.toNdefMessage()) }

    override fun close() {
        (ndef ?: formatable)?.close()
    }

    private inline fun <T> talking(block: () -> T): T = try {
        block()
    } catch (e: TagLostException) {
        throw TagGoneException(e)
    } catch (e: SecurityException) {
        // Android 13+: the handle is out of date because the tag has left since.
        throw TagGoneException(e)
    }
}

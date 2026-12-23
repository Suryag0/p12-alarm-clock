package com.riyadm.wakenudge.domain.sleep

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is written on a bedtime tag, what a touch of one leads to, and how writing one can go. */
class BedtimeTagTest {
    private val format = BedtimeTagFormat("com.riyadm.wakenudge")
    private val token = BedtimeToken.of(ByteArray(16) { it.toByte() })!!
    private val otherToken = BedtimeToken.of(ByteArray(16) { (it + 1).toByte() })!!

    private fun external(type: String, payload: ByteArray) = TagRecord(TagRecord.TNF_EXTERNAL, type.toByteArray(), payload)
    private val webLink = TagRecord(1, "U".toByteArray(), byteArrayOf(4) + "example.org".toByteArray())
    private val empty = TagRecord(TagRecord.TNF_EMPTY, ByteArray(0), ByteArray(0))

    // ---- token -----------------------------------------------------------------------------------------------------

    @Test fun `a token survives being stored, and random ones differ`() {
        val made = BedtimeToken.random()
        assertTrue(made.matches(BedtimeToken.fromHex(made.toHex())))
        assertFalse(made.matches(BedtimeToken.random()))
        assertFalse(made.matches(null))
    }

    @Test fun `a damaged stored token is no token`() {
        for (bad in listOf(null, "", "00", "zz".repeat(16), "0".repeat(31), "0".repeat(34), "-1".repeat(16), "+1".repeat(16))) {
            assertNull("$bad", BedtimeToken.fromHex(bad))
        }
        assertNull(BedtimeToken.of(ByteArray(15)))
        assertNull(BedtimeToken.of(ByteArray(0)))
    }

    @Test fun `a token never prints itself`() {
        assertFalse(token.toString().contains(token.toHex()))
        assertFalse("$token".contains("0001"))
    }

    // ---- records ---------------------------------------------------------------------------------------------------

    @Test fun `what is written is found again, token first and the app named last`() {
        val records = format.full(token)
        assertTrue(token.matches(format.tokenIn(records)))
        assertEquals("com.riyadm.wakenudge:sleep", String(records.first().type))
        assertEquals("android.com:pkg", String(records.last().type))
        assertEquals("com.riyadm.wakenudge", String(records.last().payload))
    }

    @Test fun `the type is compared without regard to case`() {
        val ours = format.full(token).first()
        assertTrue(token.matches(format.tokenIn(listOf(external("COM.Riyadm.WakeNudge:Sleep", ours.payload)))))
    }

    @Test fun `other records, other apps and garbage carry no token`() {
        val good = format.full(token).first().payload
        val cases = mapOf(
            "nothing" to emptyList(),
            "an empty record" to listOf(empty),
            "a web link" to listOf(webLink),
            "another app" to listOf(external("com.example:sleep", good)),
            "the debug build" to listOf(external("com.riyadm.wakenudge.debug:sleep", good)),
            "our type but not external" to listOf(TagRecord(2, "com.riyadm.wakenudge:sleep".toByteArray(), good)),
            "no payload" to listOf(external("com.riyadm.wakenudge:sleep", ByteArray(0))),
            "a short payload" to listOf(external("com.riyadm.wakenudge:sleep", good.copyOf(16))),
            "a long payload" to listOf(external("com.riyadm.wakenudge:sleep", good + 0)),
            "a huge payload" to listOf(external("com.riyadm.wakenudge:sleep", ByteArray(100_000))),
            "a later version" to listOf(external("com.riyadm.wakenudge:sleep", byteArrayOf(2) + good.drop(1))),
        )
        cases.forEach { (what, records) -> assertNull(what, format.tokenIn(records)) }
        assertTrue(format.isBedtimeTag(cases.getValue("a later version")))
        assertFalse(format.isBedtimeTag(cases.getValue("another app")))
    }

    @Test fun `a wrong token is read but does not match`() {
        val read = format.tokenIn(format.full(otherToken))
        assertNotNull(read)
        assertFalse(token.matches(read))
    }

    @Test fun `the smallest tags get the token alone, and smaller ones nothing`() {
        // Header, two lengths, 26 characters of type, a version byte and the token.
        assertEquals(46, format.fitting(token, 46)!!.sumOf { it.byteSize })
        assertEquals(1, format.fitting(token, 46)!!.size)
        assertNull(format.fitting(token, 45))
        assertEquals(2, format.fitting(token, 137)!!.size)
        assertTrue(token.matches(format.tokenIn(format.fitting(token, 46)!!)))
    }

    // ---- what a touch does -----------------------------------------------------------------------------------------

    /** Every combination, against the rules written out one by one. */
    @Test fun `the whole decision table`() {
        val yesNo = listOf(false, true)
        for (alarm in yesNo) for (right in yesNo) for (tracking in yesNo) for (snoozed in yesNo) for (justUp in yesNo) for (missing in yesNo) {
            val got = BedtimeTagPolicy.decide(alarm, right, tracking, snoozed, justUp, missing)
            val name = "alarm=$alarm token=$right tracking=$tracking snoozed=$snoozed justUp=$justUp missing=$missing"
            if (alarm) assertEquals(name, BedtimeTagOutcome.LEAVE_THE_ALARM, got)
            if (!alarm && !right) assertEquals(name, BedtimeTagOutcome.NOT_SET_UP, got)
            if (!alarm && right && tracking) assertEquals(name, BedtimeTagOutcome.ALREADY_TRACKING, got)
            if (!alarm && right && !tracking && snoozed) assertEquals(name, BedtimeTagOutcome.ALARM_SNOOZED, got)
            if (!alarm && right && !tracking && !snoozed && justUp) assertEquals(name, BedtimeTagOutcome.JUST_UP, got)
            if (!alarm && right && !tracking && !snoozed && !justUp) assertEquals(name, if (missing) BedtimeTagOutcome.ASK_THEN_START else BedtimeTagOutcome.START, got)
            val starts = got == BedtimeTagOutcome.START || got == BedtimeTagOutcome.ASK_THEN_START
            assertEquals("$name may start only with the right token, no alarm and nothing running", right && !alarm && !tracking && !snoozed && !justUp, starts)
        }
    }

    /** The phone lay on the tag all night: unlocking it after the alarm makes Android read the tag once more. */
    @Test fun `right after a night or an alarm a touch starts nothing`() {
        val now = 1_000_000_000L
        val night = now - 8 * 3_600_000L
        val justNow = now - 60_000L
        val longAgo = now - BedtimeTagPolicy.JUST_UP_MS
        assertTrue("a night that just ended", BedtimeTagPolicy.justUp(now, night..justNow, null))
        assertTrue("an alarm that was just dismissed, tracked or not", BedtimeTagPolicy.justUp(now, null, justNow))
        assertTrue("the older of the two does not hide the newer", BedtimeTagPolicy.justUp(now, night..longAgo, justNow))
        assertTrue("to the last moment", BedtimeTagPolicy.justUp(now, null, longAgo + 1))
        assertFalse("both long ago", BedtimeTagPolicy.justUp(now, night..longAgo, longAgo))
        assertFalse("nothing yet", BedtimeTagPolicy.justUp(now, null, null))
    }

    @Test fun `trying the tag out a few times in a row works`() {
        val now = 1_000_000_000L
        val short = SleepLimits.SHORT_SESSION_MS - 1
        assertFalse(BedtimeTagPolicy.justUp(now, (now - 1_000 - short)..(now - 1_000), null))
        assertTrue(BedtimeTagPolicy.justUp(now, (now - 1_000 - SleepLimits.SHORT_SESSION_MS)..(now - 1_000), null))
    }

    @Test fun `an end in the future, after the clock was set back, does not block the tag`() {
        val now = 1_000_000_000L
        assertFalse(BedtimeTagPolicy.justUp(now, null, now + 3_600_000L))
        assertFalse(BedtimeTagPolicy.justUp(now, (now - 3_600_000L)..(now + 3_600_000L), null))
    }

    // ---- writing ---------------------------------------------------------------------------------------------------

    private val uid = byteArrayOf(4, 1, 2, 3)

    /** A tag that behaves until told otherwise. */
    private inner class FakeTag(
        var content: TagContent = TagContent.Records(emptyList()),
        override var kind: TagPort.Kind = TagPort.Kind.NDEF,
        override var writable: Boolean = true,
        override var capacity: Int = 137,
        var onConnect: () -> Unit = {},
        var onRead: () -> Unit = {},
        var onWrite: () -> Unit = {},
        var keepsWrites: Boolean = true,
    ) : TagPort {
        var writes = 0
        var closed = 0
        override fun connect() = onConnect()
        override fun read(): TagContent { onRead(); return content }
        override fun write(records: List<TagRecord>) { writes++; onWrite(); if (keepsWrites) content = TagContent.Records(records) }
        override fun format(records: List<TagRecord>) = write(records)
        override fun close() { closed++ }
    }

    private fun setup() = BedtimeTagSetup(format, token)
    private fun records(vararg r: TagRecord) = TagContent.Records(r.toList())

    @Test fun `a blank tag is written and read back`() {
        for (blank in listOf(records(), records(empty))) {
            val tag = FakeTag(blank)
            assertEquals(TagWriteResult.READY, setup().attempt(uid, tag))
            assertEquals(1, tag.writes)
            assertEquals(1, tag.closed)
            assertTrue(token.matches(format.tokenIn((tag.content as TagContent.Records).records)))
        }
    }

    @Test fun `a tag that already carries this token is ready without writing, even a locked one`() {
        val tag = FakeTag(TagContent.Records(format.full(token)), writable = false)
        assertEquals(TagWriteResult.READY, setup().attempt(uid, tag))
        assertEquals(0, tag.writes)
    }

    @Test fun `other content is replaced only after a yes, and only on that tag`() {
        val setup = setup()
        val cases = mapOf(
            records(webLink) to TagWriteResult.HAS_OTHER_CONTENT,
            TagContent.Unreadable to TagWriteResult.HAS_OTHER_CONTENT,
            TagContent.Records(format.full(otherToken)) to TagWriteResult.HAS_OTHER_BEDTIME_TAG,
        )
        cases.forEach { (content, expected) ->
            val tag = FakeTag(content)
            assertEquals(expected, setup.attempt(uid, tag))
            assertEquals(0, tag.writes)
            assertEquals("nothing changed", content, tag.content)
        }
        setup.allowOverwrite(uid)
        assertEquals(TagWriteResult.HAS_OTHER_CONTENT, setup.attempt(byteArrayOf(9, 9, 9, 9), FakeTag(records(webLink))))
        assertEquals(TagWriteResult.READY, setup.attempt(uid, FakeTag(records(webLink))))
    }

    @Test fun `tags that cannot be used say why and are left alone`() {
        val setup = setup()
        val cases = listOf(
            FakeTag(writable = false) to TagWriteResult.READ_ONLY,
            FakeTag(records(webLink), writable = false) to TagWriteResult.READ_ONLY,
            FakeTag(capacity = 45) to TagWriteResult.TOO_SMALL,
            FakeTag(records(webLink), capacity = 45) to TagWriteResult.TOO_SMALL,
            FakeTag(kind = TagPort.Kind.UNSUPPORTED) to TagWriteResult.UNSUPPORTED,
        )
        cases.forEach { (tag, expected) ->
            assertEquals(expected, setup.attempt(uid, tag))
            assertEquals(0, tag.writes)
        }
    }

    @Test fun `a formatted tag has to be touched again, and is then ready`() {
        val setup = setup()
        val tag = FakeTag(kind = TagPort.Kind.FORMATABLE, capacity = 0)
        assertEquals(TagWriteResult.TOUCH_AGAIN, setup.attempt(uid, tag))
        tag.kind = TagPort.Kind.NDEF
        assertEquals(TagWriteResult.READY, setup.attempt(uid, tag))
        assertEquals(1, tag.writes)
    }

    @Test fun `pulled away at any moment is told apart from a failure, and the tag is closed`() {
        val gone: () -> Unit = { throw TagGoneException() }
        val broken: () -> Unit = { throw IOException("no") }
        for (kind in listOf(TagPort.Kind.NDEF, TagPort.Kind.FORMATABLE)) {
            for ((how, expected) in listOf(gone to TagWriteResult.LOST, broken to TagWriteResult.FAILED)) {
                for (tag in listOf(FakeTag(kind = kind, onConnect = how), FakeTag(kind = kind, onWrite = how))) {
                    assertEquals(expected, setup().attempt(uid, tag))
                    assertEquals(1, tag.closed)
                }
            }
        }
        assertEquals(TagWriteResult.LOST, setup().attempt(uid, FakeTag(onRead = gone)))
        assertEquals(TagWriteResult.FAILED, setup().attempt(uid, FakeTag(onRead = { throw IllegalStateException() })))
    }

    @Test fun `a tag left half written is finished on the next touch without a question`() {
        val setup = setup()
        val tag = FakeTag(onWrite = { throw TagGoneException() })
        assertEquals(TagWriteResult.LOST, setup.attempt(uid, tag))
        tag.content = TagContent.Unreadable
        tag.onWrite = {}
        assertEquals(TagWriteResult.READY, setup.attempt(uid, tag))
    }

    @Test fun `a tag that does not keep what was written is not called ready`() {
        val tag = FakeTag(keepsWrites = false)
        assertEquals(TagWriteResult.FAILED, setup().attempt(uid, tag))
    }

    @Test fun `the caller's id array is copied`() {
        val mine = uid.copyOf()
        val setup = setup().also { it.allowOverwrite(mine) }
        mine[0] = 0
        assertEquals(TagWriteResult.READY, setup.attempt(uid, FakeTag(records(webLink))))
        assertArrayEquals(byteArrayOf(4, 1, 2, 3), uid)
    }
}

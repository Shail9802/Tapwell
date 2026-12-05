package app.tapwell

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.FormatException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import java.io.IOException
import android.os.BadParcelableException
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.IntentCompat

internal const val TAG_REMOVAL_DEBOUNCE_MS = 600

internal object TagScanFeedback {
    private var previousIdentity: String? = null
    private var previousScanAt = 0L

    fun show(context: Context, tag: ScannedTag, message: String, passive: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        val duplicate = passive && tag.identity == previousIdentity && now - previousScanAt < 1_500
        previousIdentity = tag.identity
        previousScanAt = now
        if (!duplicate) Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        return !duplicate
    }
}

/** Handles NFC text and ID-only tags when the user taps outside Tapwell's foreground scanner. */
class TagNoticeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val textTag = intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED && intent.type == "text/plain"
            // ID-only stickers carry no NDEF, so Android offers them through TECH_DISCOVERED instead.
            if (!textTag && intent.action != NfcAdapter.ACTION_TECH_DISCOVERED) return
            val tag = IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, Tag::class.java) ?: return
            val message = dispatchedNdefMessage(intent, tag)
            if (!handlePassiveTag(this, tag, message)) openStockViewer(tag, message)
        } catch (_: BadParcelableException) {
            // A malformed NFC intent has no tag to display.
        } finally {
            finish()
        }
    }

    private fun openStockViewer(tag: Tag, message: NdefMessage?) {
        // Text records share one MIME type. Send non-Tapwell tags to the stock Android viewer.
        val display = Intent(NfcAdapter.ACTION_TECH_DISCOVERED)
            .setClassName("com.android.apps.tag", "com.android.apps.tag.TagViewer")
            .putExtra(NfcAdapter.EXTRA_TAG, tag)
        if (message != null) display.putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(message))
        try {
            startActivity(display)
        } catch (_: ActivityNotFoundException) {
            // This device has no stock Android tag viewer.
        } catch (_: SecurityException) {
            // Some devices restrict the stock viewer to the NFC system service.
        }
    }
}

/** Message carried by an NFC dispatch intent, if Android already read one. */
internal fun dispatchedNdefMessage(intent: Intent, tag: Tag): NdefMessage? =
    Ndef.get(tag)?.cachedNdefMessage
        ?: IntentCompat.getParcelableArrayExtra(intent, NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
            ?.singleOrNull() as? NdefMessage

/**
 * Handles a tag scanned while no Tapwell scanner is waiting for it: names a paired tag and asks before
 * logging its habit. Returns false for tags Tapwell doesn't know, so callers can hand them on.
 */
internal fun handlePassiveTag(context: Context, tag: Tag, message: NdefMessage?): Boolean {
    val reading = readNfcTag(tag, message)
    val store = Store.get(context)
    val focus = TagRole.FOCUS.slot
    val habit = store.habits().firstOrNull { store.matches(it.tagSlot, reading) }
    val slot = if (store.matches(focus, reading)) focus else habit?.tagSlot
    val feedback = slot?.let { tagScanMessage(it, store.pairedLabel(it, reading)) }
        ?: if (reading.code != null) "Unpaired Tapwell Tag" else return false
    NfcAdapter.getDefaultAdapter(context)?.ignore(tag, TAG_REMOVAL_DEBOUNCE_MS, null, null)
    val fresh = TagScanFeedback.show(context, reading, feedback, passive = true)
    if (fresh && habit != null && slot == habit.tagSlot &&
        store.canConfirmHabitLog(habit, reading, manualTracking = true)
    ) {
        HabitTapActivity.prompt(context, habit, reading, manualTracking = true)
    }
    return true
}

internal fun readNfcTag(tag: Tag, message: NdefMessage? = Ndef.get(tag)?.cachedNdefMessage): ScannedTag {
    val uid = tag.id?.takeIf { it.isNotEmpty() }?.joinToString("") { "%02x".format(it) }
    val record = message?.records?.singleOrNull()
    val code = record?.let(::readTagfoldCode)
    return ScannedTag(uid, code)
}

private fun readTagfoldCode(record: NdefRecord): String? {
    if (record.tnf != NdefRecord.TNF_WELL_KNOWN || !record.type.contentEquals(NdefRecord.RTD_TEXT)) return null
    val payload = record.payload
    if (payload.isEmpty()) return null
    val status = payload[0].toInt() and 0xff
    val textStart = 1 + (status and 0x3f)
    if (textStart >= payload.size) return null
    val encoding = if (status and 0x80 == 0) Charsets.UTF_8 else Charsets.UTF_16
    return tagfoldIdentity(String(payload, textStart, payload.size - textStart, encoding))
}

private const val LINK_TEXT = "Tapwell tag"

/** Text record first (routes through Tapwell's text/plain filter), then an app record so no other app competes. */
private fun tapwellLinkMessage(packageName: String) = NdefMessage(arrayOf(
    NdefRecord.createTextRecord("en", LINK_TEXT),
    NdefRecord.createApplicationRecord(packageName)
))

private fun isTapwellLink(message: NdefMessage, packageName: String): Boolean =
    message.records.any { it.tnf == NdefRecord.TNF_EXTERNAL_TYPE && String(it.type) == "android.com:pkg" && String(it.payload) == packageName }

/**
 * Writes Tapwell's app link to a sticker paired by its hardware ID, so Android opens Tapwell directly instead
 * of asking which app should handle it. Never overwrites other data. Returns an error message, or null when done.
 * Runs on the NFC reader thread: tag I/O blocks.
 */
internal fun writeTapwellLink(tag: Tag, packageName: String): String? {
    val message = tapwellLinkMessage(packageName)
    try {
        Ndef.get(tag)?.let { ndef ->
            ndef.connect()
            try {
                val existing = ndef.ndefMessage
                if (existing != null && existing.records.any { it.tnf != NdefRecord.TNF_EMPTY }) {
                    return if (isTapwellLink(existing, packageName)) null
                    else "This tag already holds other data, so Tapwell won’t overwrite it. It still works inside Tapwell."
                }
                if (!ndef.isWritable) return "This tag is read-only. It still works inside Tapwell."
                if (ndef.maxSize < message.byteArrayLength) return "This tag is too small for the link. It still works inside Tapwell."
                ndef.writeNdefMessage(message)
            } finally {
                runCatching { ndef.close() }
            }
            return null
        }
        NdefFormatable.get(tag)?.let { blank ->
            blank.connect()
            try {
                blank.format(message)
            } finally {
                runCatching { blank.close() }
            }
            return null
        }
    } catch (_: IOException) {
        return "Couldn’t write the tag. Hold it still against your phone and try again."
    } catch (_: FormatException) {
        return "Couldn’t write the tag. Hold it still against your phone and try again."
    } catch (_: SecurityException) {
        return "The tag moved away. Hold it still against your phone and try again."
    }
    return "This tag type can’t store a link on this phone. It still works inside Tapwell."
}

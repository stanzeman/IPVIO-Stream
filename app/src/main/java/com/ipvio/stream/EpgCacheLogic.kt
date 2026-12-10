package com.ipvio.stream

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Rules for the stored copy of a guide file (T-055). Without Android, testable.
 *
 * Before, the app downloaded every XMLTV file again at each start (often tens of megabytes). Now a downloaded file is
 * kept and read again for [MAX_AGE_MS]; only then, or when the user presses "Neu laden", it is downloaded again.
 * If a download fails, a copy up to [STALE_MAX_MS] old is still read (an older guide is better than none).
 */
object EpgCacheLogic {
    /** A stored guide file younger than this is read instead of downloading it again. */
    const val MAX_AGE_MS = 12 * 3_600_000L

    /** If the download fails, a stored copy up to this age is still used. */
    const val STALE_MAX_MS = 7 * 24 * 3_600_000L

    /** File name prefix of stored guide files (all in the app's cache folder). */
    const val PREFIX = "epg_"

    /** Name of the stored copy of a guide address (hash of the trimmed address, never the address itself). */
    fun fileName(url: String): String {
        val u = url.trim()
        return PREFIX + Integer.toHexString(u.hashCode()) + "_" + u.length + ".xml"
    }

    /** true = read the stored copy instead of downloading ([ageMs] = age of the copy, negative = clock went back). */
    fun reuse(ageMs: Long, force: Boolean): Boolean = !force && ageMs in 0 until MAX_AGE_MS

    /** true = a stored copy of this age may still be used when the download failed. */
    fun fallback(ageMs: Long): Boolean = ageMs in 0 until STALE_MAX_MS

    /** Stored copies to delete: guide files whose address is no longer in use ([names] = files in the folder). */
    fun unused(names: List<String>, urls: List<String>): List<String> {
        val keep = urls.map { fileName(it) }.toSet()
        return names.filter { it.startsWith(PREFIX) && it.endsWith(".xml") && it !in keep }
    }

    /** A channel icon address is used only if it is a plain web address. */
    fun iconUrl(src: String?): String? {
        val s = src?.trim() ?: return null
        return s.takeIf { (it.startsWith("http://", true) || it.startsWith("https://", true)) && it.none { c -> c.isWhitespace() } }
    }

    // ---------------------------------------------------------------------------------------- T-153: channel list

    /** File name of the guide's channel list (all channels of all guide files, for the channel picker). */
    const val CHANNELS_FILE = "xmltv_channels.bin"
    private const val MAGIC_CH = 0x45504343   // "EPCC"
    /** Version of the channel list file: 3 adds the source host (T-188); 2 (no source) is still read. */
    private const val CH_VERSION = 3

    /** The channel list of the guide files with the addresses key [urlsKey]. */
    fun writeChannels(out: OutputStream, urlsKey: Long, list: List<EpgOverrideLogic.GuideChannel>) {
        val o = DataOutputStream(out)
        o.writeInt(MAGIC_CH); o.writeInt(CH_VERSION); o.writeLong(urlsKey)
        o.writeInt(list.size)
        for (c in list) { o.writeUTF(clip(c.id)); o.writeUTF(clip(c.name)); o.writeUTF(clip(c.icon ?: "")); o.writeUTF(clip(c.source)) }
        o.flush()
    }

    /** (addresses key, channels) or null when the file is missing, damaged or of another version. */
    fun readChannels(inp: InputStream): Pair<Long, List<EpgOverrideLogic.GuideChannel>>? = try {
        val i = DataInputStream(inp)
        val magic = i.readInt()
        val ver = i.readInt()
        if (magic != MAGIC_CH || (ver != CH_VERSION && ver != 2)) null else {
            val uk = i.readLong()
            val n = i.readInt()
            val l = ArrayList<EpgOverrideLogic.GuideChannel>(n.coerceIn(0, 200_000))
            repeat(n) { l.add(EpgOverrideLogic.GuideChannel(i.readUTF(), i.readUTF(), i.readUTF().ifEmpty { null }, if (ver >= CH_VERSION) i.readUTF() else "")) }
            uk to l
        }
    } catch (e: Exception) { null }

    /** writeUTF takes at most 65,535 bytes; titles and descriptions are far shorter (guide channel names and logo addresses are far shorter). */
    private fun clip(s: String): String = if (s.length <= 8_000) s else s.substring(0, 8_000)
}

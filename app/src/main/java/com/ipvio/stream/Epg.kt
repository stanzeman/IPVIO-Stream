package com.ipvio.stream

import android.content.Context
import android.util.Base64
import android.util.Xml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

private val FMT = object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
    override fun initialValue() = HashMap<String, SimpleDateFormat>()
}

private fun fmt(pattern: String): SimpleDateFormat {
    val loc = Lang.locale()
    val m = FMT.get()!!
    val f = m.getOrPut(pattern + "|" + loc.toLanguageTag()) { SimpleDateFormat(pattern, loc) }
    f.timeZone = epgZone()
    return f
}

/** Time zone for all clock times (setting "Time zone" under Language & Region; default: system time of the device). */
fun epgZone(): TimeZone = General.zone()

/** Clock time in the chosen format (24 h / 12 h) and in the chosen time zone. The formatters are reused per thread. */
fun hhmm(sec: Long): String = fmt(SettingsLogic.timePattern(General.timeFmt, General.sys24)).format(Date(sec * 1000))

/** Day "Mo 19.10." in the chosen time zone and language. */
fun dayLabel(sec: Long): String = fmt("EE dd.MM.").format(Date(sec * 1000))

/** Full date "Monday 19.10.2026" in the chosen time zone and language (T-262d, Schedule heading). */
fun fullDayLabel(sec: Long): String = fmt("EEEE dd.MM.yyyy").format(Date(sec * 1000))

/** Weekday name "Monday" (T-321c, first line of a Schedule day chip). */
fun weekdayLabel(sec: Long): String = fmt("EEEE").format(Date(sec * 1000))

/** Short date "Mon 21 Apr" (T-321c, second line of a Schedule day chip). */
fun shortDateLabel(sec: Long): String = fmt("EEE d MMM").format(Date(sec * 1000))

/** Short weekday "Tue" (T-321g, favourite team card). */
fun weekdayShort(sec: Long): String = fmt("EEE").format(Date(sec * 1000))

/** Weekday and day of the month "Tue 22" (T-321g, favourite games and broadcasts). */
fun dayNumLabel(sec: Long): String = fmt("EEE d").format(Date(sec * 1000))

/** Date of the Schedule heading "Saturday, 19 April" (T-321c). */
fun headingDayLabel(sec: Long): String = fmt("EEEE, d MMMM").format(Date(sec * 1000))

/** S4-13: the identifier of the playlist for the guide, catch-up, account and title requests, see [ProviderUaLogic]. */
internal object ProviderUa {
    @Volatile private var app: Context? = null

    /** Gives the playlists to read; until then requests go out as before. */
    fun attach(c: Context) { app = c.applicationContext }

    private val identify = ProviderUaLogic.Identify(BuildConfig.VERSION_NAME) {
        app?.let { c ->
            runCatching {
                PlayerUaLogic.withBackups(
                    PlaylistStore.allUrls(c).map { PlayerUaLogic.Source(it, PlaylistStore.nativeUa(c, it), PlaylistStore.customUa(c, it)) }, HostFailover.groups()
                )
            }.getOrNull()
        }.orEmpty()
    }

    fun client(base: okhttp3.OkHttpClient): okhttp3.OkHttpClient = base.newBuilder().addInterceptor(identify).build()
}

/** Shared network access for program info: one client (connections are reused) and at most 6 requests at the same time. */
object EpgNet {
    val client = ProviderUa.client(Net.withTimeouts(8, 12))
    val gate = Semaphore(6)

    /** T-515: queries that answered without any show a moment ago. */
    val nothing = EmptyAnswers<String>()
    /** T-584: addresses that failed a moment ago. Only the programme search leaves them out ([resting]), all others ask again as before. */
    private val failed = EmptyAnswers<String>()
    private val shared = SharedCalls<String, String?>(CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /** T-515: the same address asked twice at the same time is loaded once. */
    suspend fun fetch(url: String): String? = shared.run(url) {
        gate.withPermit {
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            } catch (e: Exception) {
                null
            }
        }.also { if (it == null) ProgAskLogic.noteFailed(failed, url, System.currentTimeMillis()) }
    }

    /** T-584: the short guide of [item] was empty or failed a moment ago. Same addresses as in [Epg.now]. */
    fun resting(item: Item): Boolean {
        val url = Epg.xtreamApi(item, "get_short_epg") ?: return false
        val now = System.currentTimeMillis()
        return nothing.skip(url, now) || failed.skip("$url&limit=8", now)
    }
}

object Xmltv {
    var status by mutableStateOf("Noch nicht geladen")
    var channelCount by mutableStateOf(0)
    private val client = ProviderUa.client(Net.withTimeouts(20, 180))
    /** T-704: a public guide is not the provider: no provider identification, no backup servers. */
    private val publicClient by lazy { Net.withTimeouts(20, 180) }
    private const val PUBLIC_KEYS_FILE = "epg_public.txt"
    /** T-704: guide ids of the shown guide whose shows come from a public guide (stored beside the snapshot). */
    @Volatile private var publicKeys: Set<String> = emptySet()
    // T-093: background priority, so parsing the guide does not slow down the screens and the player
    private val scope = CoroutineScope(SupervisorJob() + BgWork.io + BgWork.guard)
    private var job: Job? = null

    private fun prefs(c: Context) = c.getSharedPreferences("ipvio_epg", Context.MODE_PRIVATE)
    fun customUrl(c: Context): String = prefs(c).getString("custom", "") ?: ""
    fun setCustom(c: Context, u: String) { prefs(c).edit().putString("custom", u.trim()).apply() }

    /**
     * The guide shown now (T-059): shows per guide id, name matches (T-053), icons (T-055). A new read replaces it in one
     * step when it is complete, so shows and logos never disappear while the guide is read again.
     */
    @Volatile private var data = EpgData.EMPTY
    /** When the shown guide was read (0 = never) and for what (see [EpgSnapshot.sig]). */
    @Volatile private var loadedAt = 0L
    @Volatile private var loadedSig = 0L

    /**
     * Guide id of a channel: the manual choice (T-153, [EpgOverrideLogic.NONE] = no guide), its "tvg-id", otherwise the one
     * found by name (null = none). T-704: a "tvg-id" without shows gives way to a public guide channel matched by name.
     */
    fun idFor(item: Item): String? {
        manual[item.id]?.let { return if (it == EpgOverrideLogic.NONE) null else it }
        val d = data
        val own = item.tvgId ?: return d.byTitle[item.title]
        if (publicKeys.isEmpty() || d.progs.containsKey(own.lowercase())) return own
        return d.byTitle[item.title]?.takeIf { it in publicKeys } ?: own
    }

    // ------------------------------------------------------------------ T-153 (upstream 1.5.7), on the own guide store

    /** T-153: own guide first (true) or the playlist's guide first and the own guide only for the gaps (false, default). */
    var ownFirst by mutableStateOf(false)
        private set
    /** T-153: guide logos replace the playlist's logos (true); default false = guide logo only for channels without one. */
    var preferGuideLogos by mutableStateOf(false)
        private set
    private var settingsRead = false

    /** T-153: reads the own-guide settings once (called by [start] and the settings page). */
    fun loadSettings(c: Context) {
        if (settingsRead) return
        settingsRead = true
        EventNames.init(c)
        ChannelLogos.init(c)
        EpgShift.init(c)
        PublicGuides.init(c)
        val p = prefs(c)
        ownFirst = p.getBoolean("own_first", false)
        preferGuideLogos = p.getBoolean("guide_logos", false)
        manual = EpgOverrideLogic.decode(c.getSharedPreferences(MAP_PREFS, Context.MODE_PRIVATE).getString("map", ""))
        offsets = EpgOffsetLogic.decode(c.getSharedPreferences(MAP_PREFS, Context.MODE_PRIVATE).getString("shift", ""))
    }
    fun setOwnFirst(c: Context, on: Boolean) { ownFirst = on; prefs(c).edit().putBoolean("own_first", on).apply() }
    fun setPreferGuideLogos(c: Context, on: Boolean) { preferGuideLogos = on; prefs(c).edit().putBoolean("guide_logos", on).apply(); iconRev++ }

    /** T-153: manual choices (channel ID to guide ID or [EpgOverrideLogic.NONE]); kept apart from "ipvio_epg" and backed up. */
    const val MAP_PREFS = "ipvio_epgmap"
    @Volatile private var manual: Map<String, String> = emptyMap()

    /** T-153: manual choice of a channel: guide ID, [EpgOverrideLogic.NONE], or null = automatic. */
    fun manualFor(i: Item): String? = manual[i.id]

    /** T-153: ties [items] (a channel and its quality variants) to [guideId] ([EpgOverrideLogic.NONE] = no guide, null = automatic). */
    fun setManual(c: Context, items: List<Item>, guideId: String?) {
        loadSettings(c)
        val m = EpgOverrideLogic.with(manual, items.map { it.id }, guideId)
        manual = m
        c.getSharedPreferences(MAP_PREFS, Context.MODE_PRIVATE).edit().putString("map", EpgOverrideLogic.encode(m)).apply()
        Epg.trim()
        iconRev++
    }

    /** T-728 (#555): own time offset per channel in minutes, stored next to the manual choices. */
    @Volatile private var offsets: Map<String, Int> = emptyMap()
    fun offsetOf(i: Item): Int = if (offsets.isEmpty()) 0 else offsets[i.id] ?: 0

    /** T-728: moved lists, kept so that a channel gives the same list until its guide or its offset changes. */
    private class Moved(val from: List<EpgEntry>, val min: Int, val list: List<EpgEntry>)
    private val moved = java.util.concurrent.ConcurrentHashMap<String, Moved>()

    fun setOffset(c: Context, items: List<Item>, min: Int) {
        loadSettings(c)
        val m = EpgOffsetLogic.with(offsets, items.map { it.id }, min)
        offsets = m
        c.getSharedPreferences(MAP_PREFS, Context.MODE_PRIVATE).edit().putString("shift", EpgOffsetLogic.encode(m)).apply()
        moved.clear()
        Epg.trim()
        EpgFull.trim()
        guideChanged()
    }

    /** T-700: the guide or a setting that changes what channels show changed: rows and the sports scan read again. */
    fun guideChanged() { iconRev++ }

    /** T-704: true when the programme of [i] comes from a public guide. */
    fun isPublic(i: Item): Boolean = publicKeys.isNotEmpty() && idFor(i)?.let { it.lowercase() in publicKeys } == true

    /** T-153: all channels of the last read guide files (for the picker), empty when none was stored yet. Reads a file. */
    fun guideChannels(c: Context): List<EpgOverrideLogic.GuideChannel> = runCatching {
        File(c.cacheDir, EpgCacheLogic.CHANNELS_FILE).inputStream().buffered(1 shl 16).use { EpgCacheLogic.readChannels(it)?.second }
    }.getOrNull() ?: emptyList()

    /** T-153: reads the guide again for the last channels (after a manual choice; the shown guide stays meanwhile). */
    fun restart(c: Context) { last?.let { start(it.c, it.urls, it.items) } }

    /**
     * T-153: logo of a channel row: the playlist's logo, the guide's logo when there is none (or always with
     * [preferGuideLogos]). Other kinds keep their own logo.
     */
    fun logoFor(i: Item): String? {
        if (i.kind != Kind.LIVE) return i.logo
        if (iconRev < 0) return null   // read so the rows draw again when logos arrive
        val d = data
        val g = idFor(i)?.let { d.icons[it.lowercase()] } ?: if (i.tvgId == null) d.iconByTitle[i.title] else null
        // T-703: an own logo, or (when switched on) one of the open collection
        return ChannelLogos.apply(i, EpgOverrideLogic.logo(i.logo, g, preferGuideLogos))
    }

    fun has(id: String?): Boolean = id != null && data.progs.containsKey(id.lowercase())
    fun has(item: Item): Boolean = has(idFor(item))
    /** Name used by upstream 1.5.0 (search, phone remote); same as [has] for an item. */
    fun hasItem(item: Item): Boolean = has(item)
    fun forChannel(id: String?): List<EpgEntry> = if (id == null) emptyList() else data.progs[id.lowercase()] ?: emptyList()
    /** [realForItem], and without one the event written in the channel name (T-700, off by default). */
    fun forItem(item: Item): List<EpgEntry> = realForItem(item).ifEmpty { EventNames.entries(item) }

    /** Program of a channel with its own time offset (T-728). */
    fun realForItem(i: Item): List<EpgEntry> {
        val raw = asSent(i)
        val min = offsetOf(i)
        if (min == 0 || raw.isEmpty()) return raw
        moved[i.id]?.let { if (it.from === raw && it.min == min) return it.list }
        return EpgOffsetLogic.shift(raw, min).also { moved[i.id] = Moved(raw, min, it) }
    }

    /** The program as the guide has it, without the channel's own offset. */
    fun asSent(i: Item): List<EpgEntry> = forChannel(idFor(i))

    /** T-110 (upstream automatic device test): a guide load or read is running. */
    val busy: Boolean get() = job?.isActive == true

    /** T-110: the shown guide was cut for memory. */
    val cut: Boolean get() = truncated

    /**
     * T-108 (F37), adapted to the own guide store (T-055/T-059): frees the shows held in memory when a database-mode read runs
     * out of memory; channel logos stay. The stored copy stays, so the next [start] reads it again (loadedSig 0 = not current).
     * Returns the channels and shows freed (0, 0 = none).
     */
    fun release(): Pair<Int, Int> {
        job?.cancel()
        val d = data
        val ch = d.progs.size
        if (ch == 0) return 0 to 0
        val shows = d.progs.values.sumOf { it.size }
        data = EpgSnapshot.logosOnly(d); loadedAt = 0L; loadedSig = 0L; iconRev++
        channelCount = 0
        status = "Wird geladen …"
        return ch to shows
    }

    /** Changes when a new guide is shown, so channel lists already on screen draw new logos (read in [logo]). */
    private var iconRev by mutableStateOf(0)

    /** Upstream name of [iconRev] (read by SportWatch, upstream 1.5.8): changes when the guide logos change. */
    val logoVersion: Int get() = iconRev

    /** Logo of a channel: the playlist's own, otherwise the icon of its guide channel (null = none). Same as [logoFor]. */
    fun logo(item: Item): String? = logoFor(item)

    private fun show(d: EpgData, at: Long, sig: Long, note: String) {
        data = d; loadedAt = at; loadedSig = sig
        channelCount = d.progs.size
        iconRev++
        status = if (d.progs.isEmpty()) "Keine Programmdaten erhalten ($note)" else "Geladen: ${d.progs.size} Sender mit Programm$note"
        // T-702: not when an own guide comes first, its times would be compared instead of the provider's
        val a = last
        if (d.progs.isNotEmpty() && a != null && !(ownFirst && customUrl(a.c).isNotBlank()))
            runCatching { EpgShift.check(a.urls, a.items.filter { it.kind == Kind.LIVE }) { last?.let { start(it.c, it.urls, it.items, force = true) } } }
    }

    /** Last call of [start], for the background refresh while the app runs. */
    private class Args(val c: Context, val urls: List<String>, val items: List<Item>)
    @Volatile private var last: Args? = null
    private var ticker: Job? = null

    /** While the app runs: every [EpgSnapshot.CHECK_EVERY_MS] check whether the guide is 12 hours old, then read it again. */
    private fun ensureTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(EpgSnapshot.CHECK_EVERY_MS)
                val a = last ?: continue
                if (job?.isActive != true && EpgSnapshot.refreshDue(loadedAt, System.currentTimeMillis())) start(a.c, a.urls, a.items)
            }
        }
    }

    /**
     * Loads the XMLTV program for the visible channels (hidden languages do not even arrive).
     * Only what is needed is stored: window −1 h to +36 h, at most 80 shows per channel, description shortened,
     * equal titles only once. If memory gets tight, parsing stops and keeps what has been read so far.
     *
     * T-059: the read guide is stored on the device. A stored guide for the same addresses and channels, younger than
     * 36 hours, is shown at once after a start; it is read again only when it is 12 hours old (also while the app runs),
     * when the channels change, or when [force] is set ("Reload", "Save & load"). The guide on screen stays until the
     * new one is complete.
     */
    /** [delayMs]: at app start the guide waits a little so the home screen and the playlist get the CPU first. */
    fun start(c: Context, urls: List<String>, items: List<Item>, delayMs: Long = 0L, force: Boolean = false) {
        ProviderUa.attach(c)
        loadSettings(c)
        // T-153: the own guide addresses (one or more) before or after the playlist's
        val own = EpgOverrideLogic.orderUrls(urls, EpgOverrideLogic.splitUrls(customUrl(c)), ownFirst).filter { it.startsWith("http") }.distinct()
        // T-704: public guides come last and only fill channels the others left empty
        val public = PublicGuides.urls.filter { it !in own }.toSet()
        val all = own + public
        if (all.isEmpty()) { status = GuideSetupLogic.NO_ADDRESS; return }
        val live = items.filter { it.kind == Kind.LIVE }
        val man = manual
        val wanted = live.mapNotNull { it.tvgId?.lowercase() }.toHashSet()
        // T-153: guide channels chosen by hand are read too
        for (it in live) man[it.id]?.takeIf { v -> v != EpgOverrideLogic.NONE }?.let { v -> wanted.add(v.lowercase()) }
        // Channels without a "tvg-id" are looked up by name in the guide (T-053)
        val nameKeys = live.filter { it.tvgId == null }.map { EpgNameLogic.key(it.title) }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty() && nameKeys.isEmpty()) { status = "Playlist enthält keine Sender-IDs (tvg-id)"; return }
        // Channels with archive (catchup): also keep past shows (at most 7 days, memory)
        val past = HashMap<String, Int>()
        for (it in items) {
            val id = it.tvgId ?: continue
            val d = Catchup.of(it)?.days ?: continue
            val k = id.lowercase()
            past[k] = maxOf(past[k] ?: 0, d.coerceAtMost(7))
        }
        val app = c.applicationContext
        val dir = app.cacheDir
        val snapFile = File(app.filesDir, EpgSnapshot.FILE)
        val sig = EpgSnapshot.sig(all, wanted, nameKeys, past)
        last = Args(app, urls, items)
        ensureTicker()
        job?.cancel()
        job = scope.launch {
            val now = System.currentTimeMillis()
            // 1. Stored guide for the same channels: show it at once (no reading, no download)
            if (loadedSig != sig && !force) {
                val st = runCatching { if (snapFile.exists()) java.io.FileInputStream(snapFile).use { EpgSnapshot.read(it) } else null }.getOrNull()
                if (st != null) publicKeys = runCatching { File(app.filesDir, PUBLIC_KEYS_FILE).readLines().toSet() }.getOrDefault(emptySet())
                if (st != null) EpgShift.readApplied(app)   // T-702: what the stored copy was moved by
                if (st != null && EpgSnapshot.usable(st.savedAt, st.sig, sig, now)) show(st.data, st.savedAt, st.sig, "")
                // Older than 36 hours (or other channels): its shows are over, but logos and matches are still right.
                // Show them at once; the guide itself is read below (loadedSig 0 = not the current guide).
                else if (st != null && data.progs.isEmpty() && data.icons.isEmpty() && EpgSnapshot.logosUsable(st.savedAt, now)) {
                    data = EpgSnapshot.logosOnly(st.data); loadedAt = 0L; loadedSig = 0L; iconRev++
                }
            }
            // 2. Shown guide fits and is younger than 12 hours: nothing to do
            if (!force && loadedSig == sig && !EpgSnapshot.refreshDue(loadedAt, now)) return@launch
            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
            val visibleBefore = data.progs.isNotEmpty()
            // T-096 (upstream): with a guide on screen the reading waits for a moment without keys (the XML parse is the
            // heaviest CPU work after the start). Without a guide, or with "Reload", it starts at once.
            if (!force && visibleBefore) Calm.await()
            if (!visibleBefore) status = "Wird geladen …"
            val map = HashMap<String, MutableList<EpgEntry>>()
            var err: String? = null
            truncated = false
            val byName = HashMap<String, MutableSet<String>>()
            val extra = HashSet<String>()
            val icon = HashMap<String, String>()
            // T-153: all channels of the guide files, for the channel picker (first file wins an ID)
            val guideDir = LinkedHashMap<String, EpgOverrideLogic.GuideChannel>()
            // Stored copies of addresses no longer in use are removed (T-055)
            runCatching { EpgCacheLogic.unused(dir.list()?.toList() ?: emptyList(), all).forEach { File(dir, it).delete() } }
            // A due refresh downloads again; a changed channel list reads the stored file (if younger than 12 hours)
            val download = force || (loadedSig == sig && EpgSnapshot.refreshDue(loadedAt, now))
            // T-704: what only a public guide has: guide ids with its shows, and its channels by name
            val fromPublic = HashSet<String>()
            val publicNames = HashMap<String, MutableSet<String>>()
            // Names of the channels the provider's and the own guide left without shows (also those with a "tvg-id")
            val gaps by lazy {
                live.filter { ch ->
                    val id = ch.tvgId?.lowercase()
                    if (id != null) map[id].isNullOrEmpty() else byName[EpgNameLogic.key(ch.title)].orEmpty().all { map[it].isNullOrEmpty() }
                }
            }
            val gapKeys by lazy { gaps.map { EpgNameLogic.key(it.title) }.filter { it.isNotEmpty() }.toSet() }
            val shifted = HashMap<String, Long>()   // T-702: provider host to the correction its shows are read with
            for (u in all) {
                if (!isActive) break
                val shift = EpgShift.shiftFor(u)
                if (EpgShift.isProviderGuide(u)) shifted[EpgOverrideLogic.hostOf(u)] = shift
                // The shows of a public file are read apart; also what was read before a break is used
                val part = HashMap<String, MutableList<EpgEntry>>()
                val partIcons = HashMap<String, String>()
                try {
                    val f = fetch(u, File(dir, EpgCacheLogic.fileName(u)), download, if (u in public) publicClient else client)
                    if (u in public) parse(f, wanted, part, past, gapKeys, publicNames, HashSet(), partIcons, guideDir, EpgOverrideLogic.hostOf(u)) { isActive }
                    else parse(f, wanted, map, past, nameKeys, byName, extra, icon, guideDir, EpgOverrideLogic.hostOf(u), shift) { isActive }
                } catch (e: Exception) {
                    err = if (e is PlaylistError) e.message else e.javaClass.simpleName
                    // T-678: the XZ dictionary of this file is too large for this device
                    if (e is org.tukaani.xz.MemoryLimitException) Diag.note("Guide: .xz file needs ${e.memoryNeeded / 1024} MiB to unpack, limit on this device ${e.memoryLimit / 1024} MiB")
                }
                catch (e: OutOfMemoryError) {
                    // T-093 (upstream): a guide too large for the memory: keep what was read, no crash
                    truncated = true; err = "OutOfMemoryError"; break
                }
                for ((k, v) in part) if (k !in fromPublic && PublicGuideLogic.mayFill(k, map, emptyMap(), fromPublic)) { fromPublic.add(k); map[k] = v }
                for ((k, v) in partIcons) if (k !in icon) icon[k] = v
                if (truncated) break
            }
            // T-108 (F47): freed meanwhile ([release]): what was read is dropped, not shown and not stored over the good copy
            if (!isActive) return@launch
            if (guideDir.isNotEmpty()) runCatching {
                val tmp = File(dir, EpgCacheLogic.CHANNELS_FILE + ".tmp")
                tmp.outputStream().buffered(1 shl 16).use { EpgCacheLogic.writeChannels(it, all.hashCode().toLong(), guideDir.values.toList()) }
                val cf = File(dir, EpgCacheLogic.CHANNELS_FILE)
                if (!tmp.renameTo(cf)) { cf.delete(); tmp.renameTo(cf) }
            }
            guideDir.clear()
            val progs = HashMap<String, List<EpgEntry>>(map.size * 2)
            for ((k, v) in map) progs[k] = v.sortedBy { it.start }
            val byTitle = HashMap<String, String>()
            val titleIcons = HashMap<String, String>()
            for (ch in live) {
                if (ch.tvgId != null) continue
                val ids = byName[EpgNameLogic.key(ch.title)] ?: continue
                val id = EpgNameLogic.pick(ids) { g -> map[g]?.size ?: 0 }
                if (id != null) byTitle[ch.title] = id
                else ids.sorted().firstNotNullOfOrNull { icon[it] }?.let { titleIcons[ch.title] = it }
            }
            // T-704: the channels still without shows, by name in the public guides
            if (fromPublic.isNotEmpty()) byTitle.putAll(EpgNameLogic.gapMatches(
                gaps.filter { map[it.tvgId?.lowercase()].isNullOrEmpty() }.map { it.title }, byTitle.keys.toSet(), publicNames, fromPublic) { g -> map[g]?.size ?: 0 })
            val fresh = EpgData(progs, byTitle, icon, titleIcons)
            // A failed read never replaces a shown guide of the same channels
            if (!EpgSnapshot.replace(data, fresh, sameChannels = loadedSig == sig)) {
                status = "Geladen: ${data.progs.size} Sender mit Programm (Aktualisierung fehlgeschlagen: ${err ?: "leer"})"
                return@launch
            }
            val at = System.currentTimeMillis()
            publicKeys = fromPublic
            EpgShift.shown(shifted, false)
            show(fresh, at, sig, if (progs.isEmpty()) (err ?: "leer") else if (truncated) " (gekürzt, Speicher knapp)" else "")
            // Keep it for the next start (written to a temporary file first, then renamed)
            if (progs.isNotEmpty()) runCatching {
                val tmp = File(snapFile.parentFile, snapFile.name + ".tmp")
                FileOutputStream(tmp).use { EpgSnapshot.write(it, fresh, at, sig) }
                snapFile.delete()
                tmp.renameTo(snapFile)
                File(app.filesDir, PUBLIC_KEYS_FILE).writeText(fromPublic.joinToString("\n"))
                EpgShift.storeApplied(app)
            }
        }
    }

    private fun parseTime(s: String?): Long? = xmltvTime(s)

    /**
     * T-108 (F39): memory check of the guide reads. On Android System.gc() normally does not collect, so the heap use includes
     * garbage; the check decides after a real collection, forced at most every 5 s ([GcGate]).
     */
    private fun memGate(): GcGate {
        val rt = Runtime.getRuntime()
        return GcGate(5_000L, { (rt.totalMemory() - rt.freeMemory()).toDouble() / rt.maxMemory() }, { System.nanoTime() / 1_000_000 }, { rt.gc() })
    }

    private const val MAX_PER_CHANNEL = 80
    private const val MAX_DESC = 400
    @Volatile private var truncated = false

    private fun shortDesc(d: String): String =
        if (d.length <= MAX_DESC) d else d.substring(0, d.lastIndexOf(' ', MAX_DESC).takeIf { it > MAX_DESC / 2 } ?: MAX_DESC) + " …"

    /**
     * [nameKeys] = name keys of channels without a "tvg-id"; the guide channels that carry such a name are collected in
     * [byName] (name key to guide ids) and their ids in [extra], so their shows are read as well. The channel list of an
     * XMLTV file comes before its shows, so [extra] is complete when the first show is read.
     */
    /**
     * The guide file of [url] as a local file (T-055): the stored copy [f] if it is younger than
     * [EpgCacheLogic.MAX_AGE_MS] and not [force], otherwise a new download. If the download fails, a stored copy up to
     * [EpgCacheLogic.STALE_MAX_MS] old is used; without one the error is passed on.
     */
    private fun fetch(url: String, f: File, force: Boolean, http: okhttp3.OkHttpClient = client): File {
        val age = if (f.exists() && f.length() > 0) System.currentTimeMillis() - f.lastModified() else -1L
        if (age >= 0 && EpgCacheLogic.reuse(age, force)) return f
        val tmp = File(f.parentFile, f.name + ".part")
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw PlaylistError("HTTP ${r.code}")
                val body = r.body ?: throw PlaylistError("leer")
                FileOutputStream(tmp).use { o -> body.byteStream().use { it.copyTo(o, 1 shl 16) } }
            }
            if (tmp.length() == 0L) throw PlaylistError("leer")
            f.delete()
            if (!tmp.renameTo(f)) throw PlaylistError("Datei")
            return f
        } catch (e: Exception) {
            tmp.delete()
            if (age >= 0 && EpgCacheLogic.fallback(age)) return f
            throw e
        }
    }

    private fun parse(
        src: File, wanted: Set<String>, out: HashMap<String, MutableList<EpgEntry>>, past: Map<String, Int> = emptyMap(),
        nameKeys: Set<String> = emptySet(), byName: HashMap<String, MutableSet<String>> = HashMap(), extra: HashSet<String> = HashSet(),
        icons: HashMap<String, String> = HashMap(), guideDir: LinkedHashMap<String, EpgOverrideLogic.GuideChannel>? = null,
        source: String = "",
        /** T-702: the shows of this file are moved by this many seconds. */
        shiftSec: Long = 0L,
        active: () -> Boolean = { true }
    ) {
        FileInputStream(src).use { raw ->
            // T-678: gzip, XZ or plain XML, told apart by the first bytes
            val ins = EpgStreamLogic.open(raw, Runtime.getRuntime().maxMemory())
            val p = Xml.newPullParser()
            p.setInput(ins, null)
            val now = System.currentTimeMillis() / 1000
            val pool = StringPool()
            val gate = memGate()
            var seen = 0
            var chSeen = 0
            var dirOff = guideDir == null
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "channel") {
                    val cid = p.getAttributeValue(null, "id")?.lowercase()
                    var ic: String? = null
                    var name: String? = null
                    var inner = p.next()
                    while (!(inner == XmlPullParser.END_TAG && p.name == "channel") && inner != XmlPullParser.END_DOCUMENT) {
                        if (inner == XmlPullParser.START_TAG && p.name == "display-name" && cid != null && (nameKeys.isNotEmpty() || (!dirOff && name == null))) {
                            // Plain text of the tag (upstream 1.5.0: nextText() throws on a tag with child elements and
                            // would lose the whole guide of that source)
                            inner = p.next()
                            if (inner == XmlPullParser.TEXT) {
                                if (name == null) name = p.text?.trim()
                                val k = if (nameKeys.isEmpty()) "" else EpgNameLogic.key(p.text ?: "")
                                if (k.isNotEmpty() && k in nameKeys) { byName.getOrPut(k) { HashSet() }.add(cid); extra.add(cid) }
                            }
                            continue
                        } else if (inner == XmlPullParser.START_TAG && p.name == "icon" && ic == null) {
                            ic = EpgCacheLogic.iconUrl(p.getAttributeValue(null, "src"))
                        }
                        inner = p.next()
                    }
                    // Icon only for channels of this playlist (by tvg-id or by name), so memory stays small
                    if (cid != null && ic != null && (cid in wanted || cid in extra)) icons[cid] = ic
                    // T-153: channel list for the picker; stops when memory gets tight (the guide itself goes on)
                    if (!dirOff && cid != null && guideDir != null) {
                        if (++chSeen % 1000 == 0 && gate.tight(0.70)) dirOff = true
                        else if (cid !in guideDir) guideDir[cid] = EpgOverrideLogic.GuideChannel(cid, name ?: cid, ic, source)
                    }
                } else if (ev == XmlPullParser.START_TAG && p.name == "programme") {
                    val ch = p.getAttributeValue(null, "channel")?.lowercase()?.takeIf { it in wanted || it in extra }
                    val pd = if (ch != null) past[ch] ?: 0 else 0
                    val s = if (ch != null) parseTime(p.getAttributeValue(null, "start"))?.plus(shiftSec) else null
                    val e = if (ch != null) parseTime(p.getAttributeValue(null, "stop"))?.plus(shiftSec) else null
                    // T-315 (upstream PR #376): no text for channels, time ranges or programmes over the limit that are not stored
                    val keep = ch != null && s != null && e != null &&
                        e > now - (if (pd > 0) pd * 86400L else 3600L) && s < now + 129600 && epgSane(s, e) &&
                        (out[ch]?.size ?: 0) < MAX_PER_CHANNEL + pd * 48
                    var title = ""
                    var desc = ""
                    var inner = p.next()
                    while (!(inner == XmlPullParser.END_TAG && p.name == "programme") && inner != XmlPullParser.END_DOCUMENT) {
                        if (keep && inner == XmlPullParser.START_TAG) {
                            if (p.name == "title" && title.isEmpty()) title = p.nextText()
                            else if (p.name == "desc" && desc.isEmpty()) desc = p.nextText()
                        }
                        inner = p.next()
                    }
                    if (keep && ch != null && s != null && e != null) {
                        out.getOrPut(ch) { ArrayList() }.add(EpgEntry(pool.of(title), shortDesc(desc), s, e))
                    }
                    // Memory is getting tight: stop and keep what has been read so far (better gaps in the program than a crash)
                    // T-108 (F39): decided after a real collection (GcGate, as the playlist guards since F26): garbage counted as
                    // used memory cut the guide on a weak device ("truncated, memory tight", 3,048 of 3,062 channels)
                    if (++seen % 5000 == 0 && gate.tight(0.70)) { truncated = true; return }
                    // T-108 (F47): the load was stopped ([release]): stop reading (the caller drops what was read)
                    if (seen % 500 == 0 && !active()) return
                }
                ev = p.next()
            }
        }
    }
}

/** Small cache with an upper limit: the most recently used entries stay, the oldest drop out. */
class LruCache<K, V>(private val max: Int) {
    private val map = object : LinkedHashMap<K, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > max
    }
    @Synchronized operator fun get(k: K): V? = map[k]
    @Synchronized operator fun set(k: K, v: V) { map[k] = v }
    @Synchronized fun clear() = map.clear()
}

object Epg {
    private val cache = LruCache<String, Pair<Long, List<EpgEntry>>>(400)
    fun trim() { cache.clear(); EpgNet.nothing.clear() }
    private val LIVE_RE = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.\w+)?(?:\?.*)?$""")

    fun supported(item: Item): Boolean = LIVE_RE.matches(item.url) || Xmltv.has(item)

    /** Address of the Xtream program query [action] for a channel or null if the channel has no Xtream address. */
    internal fun xtreamApi(item: Item, action: String): String? {
        val p = LIVE_RE.find(item.url)?.groupValues ?: return null
        return "${p[1]}/player_api.php?username=${p[2]}&password=${p[3]}&action=$action&stream_id=${p[4]}"
    }

    /** Xtream delivers title and description Base64-encoded, but some providers in plain text. */
    private fun decode(s: String): String {
        if (s.isBlank()) return ""
        return try {
            val d = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
            if (d.isBlank() || d.contains('\uFFFD')) s else d
        } catch (e: Exception) {
            s
        }
    }

    /** Reads "epg_listings" of an Xtream response; broken entries are skipped. Result sorted by start time. */
    internal fun parseListings(body: String, keep: (start: Long, end: Long) -> Boolean = { _, _ -> true }): List<EpgEntry> {
        val out = ArrayList<EpgEntry>()
        try {
            val a = JSONObject(body).optJSONArray("epg_listings")
            if (a != null) for (x in 0 until a.length()) {
                val o = a.optJSONObject(x) ?: continue
                val s = o.optString("start_timestamp").toLongOrNull() ?: continue
                val e = o.optString("stop_timestamp").toLongOrNull() ?: continue
                if (!epgSane(s, e) || !keep(s, e)) continue
                out.add(EpgEntry(decode(o.optString("title")), decode(o.optString("description")), s, e))
            }
        } catch (e: Exception) {
        }
        out.sortBy { it.start }
        return out
    }

    /** Running and upcoming shows of a channel. Order: cache, loaded XMLTV (immediately), then Xtream query. */
    suspend fun now(item: Item): List<EpgEntry> {
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000
        cache[item.id]?.let { if (nowMs - it.first < 120_000) return it.second }
        // Everything below (XMLTV filter, JSON parsing, Base64) runs off the main thread, whoever calls this
        return withContext(Dispatchers.Default) { nowFresh(item, nowMs, nowSec) }
    }

    private suspend fun nowFresh(item: Item, nowMs: Long, nowSec: Long): List<EpgEntry> {
        val local = Xmltv.realForItem(item).filter { it.end > nowSec }
        if (local.isNotEmpty() && current(local) != null && !Xmltv.isPublic(item)) return local.take(8).also { cache[item.id] = nowMs to it }
        val url = xtreamApi(item, "get_short_epg")
        if (url != null && !EpgNet.nothing.skip(url, nowMs)) {
            val body = EpgNet.fetch("$url&limit=8")
            if (body != null) {
                val out = EpgOffsetLogic.shift(parseListings(body), Xmltv.offsetOf(item)).filter { it.end > nowSec }
                if (out.isNotEmpty()) { cache[item.id] = nowMs to out; return out }
                EpgNet.nothing.empty(url, System.currentTimeMillis())
            }
        }
        // T-700: a real guide entry always wins over the channel name
        return local.take(8).ifEmpty { EventNames.entries(item).filter { it.end > nowSec } }
    }

    /** Cached result of [now] if it is still fresh, without any lookup or network (cheap enough for composition). */
    fun peek(item: Item): List<EpgEntry>? {
        val c = cache[item.id] ?: return null
        return if (System.currentTimeMillis() - c.first < 120_000) c.second else null
    }

    fun current(list: List<EpgEntry>): EpgEntry? {
        val n = System.currentTimeMillis() / 1000
        return list.firstOrNull { n >= it.start && n < it.end }
    }
}

data class Seg(val label: String, val start: Long, val end: Long)

object IntroDb {
    private val client = Net.base

    suspend fun get(tmdbId: Int, season: Int, episode: Int, durMs: Long): List<Seg> {
        val tv = if (season > 0 && episode > 0) "&season=$season&episode=$episode" else ""
        val url = "https://api.theintrodb.org/v3/media?tmdb_id=$tmdbId$tv&duration_ms=$durMs"
        val body = withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string() else null
                }
            } catch (e: Exception) {
                null
            }
        } ?: return emptyList()
        val out = ArrayList<Seg>()
        try {
            val o = JSONObject(body)
            // Only plausible sections (see SegLogic): missing end times for intro/recap or an "intro" in the middle of the episode
            // would otherwise lead to buttons that do not fit
            fun read(key: String, kind: Int, label: String) {
                val a = o.optJSONArray(key) ?: return
                for (x in 0 until a.length()) {
                    val s = a.optJSONObject(x) ?: continue
                    val st = if (!s.has("start_ms") || s.isNull("start_ms")) null else s.optLong("start_ms")
                    val en = if (!s.has("end_ms") || s.isNull("end_ms")) null else s.optLong("end_ms")
                    SegLogic.clean(kind, st, en, durMs)?.let { (a0, b0) -> out.add(Seg(label, a0, b0)) }
                }
            }
            read("intro", SegLogic.INTRO, "Intro überspringen")
            read("recap", SegLogic.RECAP, "Rückblick überspringen")
            read("credits", SegLogic.CREDITS, "Abspann überspringen")
        } catch (e: Exception) {
        }
        return out
    }
}
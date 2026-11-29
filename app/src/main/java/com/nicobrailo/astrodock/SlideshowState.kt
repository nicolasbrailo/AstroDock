package com.nicobrailo.astrodock

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.nicobrailo.astrodock.alarm.AlarmRinger
import com.nicobrailo.astrodock.immich.AlbumPicture
import com.nicobrailo.astrodock.immich.ImmichClient
import com.nicobrailo.astrodock.immich.ImmichException
import com.nicobrailo.astrodock.immich.ImmichPictureInfo
import com.nicobrailo.astrodock.immich.RandomAlbumPicker
import com.nicobrailo.astrodock.presence.PortalLog
import kotlinx.coroutines.sync.Mutex
import java.time.LocalTime

// Which picture the slideshow is showing, shared by the home screen and the
// screensaver.
//
// Both run the same slideshow (SlideshowController) but never at the same time:
// the screensaver covers the home screen, and touching it brings the home
// screen back. They used to keep their own picker and history, so every switch
// jumped to an unrelated picture and the history was thrown away. Keeping that
// here, in one object for the whole process, means the slideshow simply carries
// on across the switch, in both directions.
//
// Only the picture bookkeeping lives here. The views, the timer and the
// gestures belong to each SlideshowController.
//
// Used from the main thread, except that picking waits on the network.
class SlideshowState private constructor() {
    // Read by the views for the settings that don't decide which picture is
    // next, such as the weather panel's
    var settings: Settings? = null
        private set
    private var picker: RandomAlbumPicker? = null
    private val history = PictureHistory<AlbumPicture>(HISTORY_SIZE)
    // Picked to follow the newest picture in history, but not shown yet
    private var upcoming: AlbumPicture? = null
    // Held while picking, so the home screen and the screensaver don't both ask
    private val picking = Mutex()
    // Moved on by startNewAlbum, so a pick that was already under way, from
    // the old album, is thrown away
    private var pickGeneration = 0
    // The screen went off, so the slideshow should start a new album once it
    // is back on and showing pictures (startNewAlbum)
    var newAlbumWanted = false
    // startNewAlbum picked the new album's first picture to follow the one on
    // screen, and the slideshow is to move to it as soon as it has loaded,
    // rather than at the next tick. Here, since the home screen and the
    // screensaver can hand over before it loads.
    var newAlbumPending = false
        private set
    // Shared so the picture's details stay open (or closed) across the switch
    var infoExpanded = false

    var client: ImmichClient? = null
        private set

    val isConfigured: Boolean get() = settings?.isConfigured == true
    val slideSeconds: Int get() = settings?.slideSeconds ?: Settings.DEFAULT_SLIDE_SECONDS

    // The settings as last loaded, for the parts of the app that need more than
    // the pictures (the night rule)
    val currentSettings: Settings? get() = settings

    // When the user last touched the slideshow, so the night rule can hold off
    // for a while after someone has used the device
    var lastTouchAt: Long = 0
        private set
    // The same in wall-clock milliseconds, for the MQTT report; converting the
    // one above would come out a millisecond different on every look
    var lastTouchWallAt: Long? = null
        private set

    fun noteTouch() {
        lastTouchAt = SystemClock.elapsedRealtime()
        lastTouchWallAt = System.currentTimeMillis()
        // Somebody is there, which tells whether the camera noticed
        PortalLog.noteSomebody()
        // Touching the screen is how the alarm sound is stopped
        AlarmRinger.silence()
    }

    // When an alarm last rang. The night rule holds off for a while after
    // one, like after a touch, or an alarm set inside the night hours would
    // ring under the black cover and have the screen switched off under it.
    // Not a touch, since nobody is known to be there.
    var lastAlarmAt: Long? = null
        private set
    var lastAlarmWallAt: Long? = null
        private set

    fun noteAlarm() {
        lastAlarmAt = SystemClock.elapsedRealtime()
        lastAlarmWallAt = System.currentTimeMillis()
    }

    // When the night diagnostics' button last ended the graces above: a touch
    // or an alarm from before it holds the night rule off no longer. Kept
    // apart from them, since the wake cause and the alarm warm-up still want
    // to know when the last touch was.
    private var nightGraceEndedAt: Long = 0
    var nightGraceEndedWallAt: Long? = null
        private set

    // Lets the night rule apply at once, rather than after the touch or the
    // alarm that holds it off. The button that calls this is a touch on the
    // slideshow too, so it stops the alarm sound the way any touch does.
    fun endNightGrace() {
        nightGraceEndedAt = SystemClock.elapsedRealtime()
        nightGraceEndedWallAt = System.currentTimeMillis()
        AlarmRinger.silence()
    }

    // When the night rule last turned the screen off, or null if it hasn't.
    // Shared because the Portal's wake starts a new screensaver, which has to
    // know the screen it is on was switched off moments ago.
    var lastNightLockAt: Long? = null

    // Whether the night rule wants the screen off now: the hour is in the
    // night window and nobody has touched the slideshow for a while. Without
    // the device admin the rule does nothing at all rather than half of it,
    // since the settings screen greys it out. The slideshow asks, to go dark,
    // and so does the MQTT report, which has to know with nothing on screen.
    fun nightRuleApplies(context: Context, now: Long = SystemClock.elapsedRealtime()): Boolean =
        nightRule(context, now).applies

    // Each of the night rule's conditions, so the MQTT report can say which
    // one held it off when a screen stayed lit at night
    data class NightRule(
        // False until a slideshow has loaded the settings in this process
        val settingsLoaded: Boolean,
        val enabled: Boolean,
        val inHours: Boolean,
        val touchGrace: Boolean,
        val alarmGrace: Boolean,
        val admin: Boolean,
    ) {
        val applies: Boolean
            get() = settingsLoaded && enabled && inHours && !touchGrace && !alarmGrace && admin
    }

    fun nightRule(context: Context, now: Long = SystemClock.elapsedRealtime()): NightRule {
        val s = settings
        return NightRule(
            settingsLoaded = s != null,
            enabled = s?.nightScreenOff == true,
            inHours = s != null && ScreenControl.isNight(LocalTime.now().hour, s.nightStartHour, s.nightEndHour),
            touchGrace = lastTouchAt > nightGraceEndedAt && now - lastTouchAt < NIGHT_TOUCH_GRACE_MILLIS,
            alarmGrace = lastAlarmAt.let {
                it != null && it > nightGraceEndedAt && now - it < NIGHT_ALARM_GRACE_MILLIS
            },
            admin = ScreenControl.canTurnScreenOff(context),
        )
    }

    // When the latest touch stops holding off the night rule
    val nightGraceEndsAt: Long get() = lastTouchAt + NIGHT_TOUCH_GRACE_MILLIS

    // When the latest alarm stops holding it off, or null if none rang
    val nightAlarmGraceEndsAt: Long? get() = lastAlarmAt?.plus(NIGHT_ALARM_GRACE_MILLIS)

    // What holds the night rule off now, if anything, so the slideshow can say
    // why the screen is lit at night
    fun nightPause(context: Context, now: Long = SystemClock.elapsedRealtime()): NightPause? =
        nightPause(nightRule(context, now), nightGraceEndsAt, nightAlarmGraceEndsAt)

    // A grace holding the night rule off: `cause` is PAUSE_TOUCH or
    // PAUSE_ALARM, and `endsAt` (elapsedRealtime) is when it runs out
    data class NightPause(val cause: String, val endsAt: Long)

    // The last time a slideshow's night cover went up or down, and why: `rule`
    // for the night check, `touch` for a touch on the cover, `stop` for the
    // slideshow going away. `at` is wall-clock milliseconds. Kept here rather
    // than in each slideshow, since the handovers replace them.
    data class CoverChange(val dark: Boolean, val reason: String, val shownIn: String, val at: Long)

    var lastCoverChange: CoverChange? = null

    // The picture on screen and its neighbours
    val current: AlbumPicture? get() = history.current
    val previous: AlbumPicture? get() = history.peekBack()
    val next: AlbumPicture? get() = history.peekForward() ?: upcoming

    // Metadata of the pictures shown lately, so the switch doesn't re-fetch what
    // the other one already knows
    private val metadataCache = object : LinkedHashMap<String, ImmichPictureInfo>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImmichPictureInfo>) =
            size > METADATA_CACHE_SIZE
    }

    // Picks up settings changed since the last look. Returns true if the
    // pictures were thrown away, because the server or the sampling changed.
    fun reloadSettings(context: Context): Boolean {
        val newSettings = Settings.load(context)
        val old = settings
        settings = newSettings

        // Only the settings that decide which pictures are shown throw the
        // current ones away; changing the clock or the night hours shouldn't
        val samePictures = old != null &&
            old.serverUrl == newSettings.serverUrl &&
            old.apiKey == newSettings.apiKey &&
            old.maxPicturesPerAlbum == newSettings.maxPicturesPerAlbum &&
            old.percentOfAlbum == newSettings.percentOfAlbum &&
            old.albumFilter == newSettings.albumFilter
        if (samePictures) {
            // Pick up albums added on the server since the list was fetched
            picker?.refresh()
            return false
        }

        history.clear()
        upcoming = null
        newAlbumPending = false
        metadataCache.clear()
        if (!newSettings.isConfigured) {
            client = null
            picker = null
            return true
        }
        val c = ImmichClient(newSettings.serverUrl, newSettings.apiKey)
        client = c
        picker = RandomAlbumPicker(
            c, newSettings.maxPicturesPerAlbum, newSettings.percentOfAlbum, newSettings.albumFilter
        )
        return true
    }

    // Makes sure there's a picture on screen and one ready after it. Returns
    // what happened, so the caller can show the pictures or the error.
    suspend fun pickAhead(): PickResult {
        val p = picker ?: return PickResult.Nothing
        // Someone else is already picking; they'll report the result
        if (!picking.tryLock()) return PickResult.Nothing
        try {
            val needed = current == null || (history.atNewest && upcoming == null)
            if (!needed) return PickResult.Nothing

            val generation = pickGeneration
            val picture = p.next()
            // The settings changed while we waited on the network
            if (p !== picker) return PickResult.Nothing
            // From the album startNewAlbum left
            if (generation != pickGeneration) return PickResult.Stale
            if (current == null) history.add(picture) else upcoming = picture
            return PickResult.Picked
        } catch (e: ImmichException) {
            Log.w(TAG, "Can't pick a picture", e)
            return PickResult.Failed(e.message.orEmpty())
        } finally {
            picking.unlock()
        }
    }

    // Moves to the next picture, which must already be known (see `next`)
    fun goForward(): Boolean {
        newAlbumPending = false
        if (!history.atNewest) return history.forward() != null
        val picture = upcoming ?: return false
        history.add(picture)
        upcoming = null
        return true
    }

    fun goBack(): Boolean {
        // Somebody is browsing; the new album can come at the next tick
        newAlbumPending = false
        return history.back() != null
    }

    // Leaves the album on screen for a new one: the next picture is the first
    // of the next album, and the pictures after this one in the history are
    // forgotten, so that is the one that follows it. The caller then picks it
    // (pickAhead) and moves to it once loaded (newAlbumPending).
    fun startNewAlbum() {
        newAlbumWanted = false
        val p = picker ?: return
        p.skipAlbum()
        history.dropForward()
        upcoming = null
        pickGeneration++
        newAlbumPending = true
    }

    // Forgets the picture picked for later, after it turned out not to load, so
    // the next pick chooses another one
    fun dropUpcoming() {
        upcoming = null
    }

    // The picture's metadata, fetched once and then remembered. Null if it
    // can't be fetched; the overlay then shows nothing for that picture.
    suspend fun metadata(id: String): ImmichPictureInfo? {
        metadataCache[id]?.let { return it }
        val c = client ?: return null
        return try {
            c.getPictureMetadata(id).also { metadataCache[id] = it }
        } catch (e: ImmichException) {
            Log.w(TAG, "Can't get metadata of picture $id", e)
            null
        }
    }

    sealed interface PickResult {
        // Nothing needed picking, or someone else is picking
        data object Nothing : PickResult
        data object Picked : PickResult
        // What was picked is no longer wanted, so pick again
        data object Stale : PickResult
        data class Failed(val message: String) : PickResult
    }

    companion object {
        private const val TAG = "SlideshowState"

        // How many pictures the user can swipe back through
        private const val HISTORY_SIZE = 20
        private const val METADATA_CACHE_SIZE = 60
        // How long a touch keeps the screen on during the night hours
        private const val NIGHT_TOUCH_GRACE_MILLIS = 5 * 60 * 1000L
        // And an alarm: long enough to wake up to it
        private const val NIGHT_ALARM_GRACE_MILLIS = 30 * 60 * 1000L

        const val PAUSE_TOUCH = "touch"
        const val PAUSE_ALARM = "alarm"

        // Only a grace that is all that stands between the night rule and the
        // screen counts: by day, or without the device admin, nothing is
        // paused. With both graces running, the one that lasts longer is what
        // keeps the screen lit, so that is the one named.
        fun nightPause(rule: NightRule, touchGraceEndsAt: Long, alarmGraceEndsAt: Long?): NightPause? {
            if (!(rule.settingsLoaded && rule.enabled && rule.inHours && rule.admin)) return null
            val touch = NightPause(PAUSE_TOUCH, touchGraceEndsAt).takeIf { rule.touchGrace }
            val alarm = alarmGraceEndsAt?.takeIf { rule.alarmGrace }?.let { NightPause(PAUSE_ALARM, it) }
            return listOfNotNull(touch, alarm).maxByOrNull { it.endsAt }
        }

        // The home screen and the screensaver are in the same process, so one
        // object is all it takes to share the slideshow between them
        val shared: SlideshowState by lazy { SlideshowState() }
    }
}

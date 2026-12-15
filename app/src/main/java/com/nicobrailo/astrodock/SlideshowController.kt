package com.nicobrailo.astrodock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.ViewSizeResolver
import com.nicobrailo.astrodock.apps.HomeEntry
import com.nicobrailo.astrodock.apps.HomePins
import com.nicobrailo.astrodock.apps.LauncherApp
import com.nicobrailo.astrodock.apps.LauncherModel
import com.nicobrailo.astrodock.apps.PinnedShortcut
import com.nicobrailo.astrodock.alarm.AlarmReceiver
import com.nicobrailo.astrodock.immich.AlbumFilter
import com.nicobrailo.astrodock.immich.AlbumPicture
import com.nicobrailo.astrodock.immich.ImmichClient
import com.nicobrailo.astrodock.immich.ImmichPictureInfo
import com.nicobrailo.astrodock.immich.ImmichPictureSize
import com.nicobrailo.astrodock.media.NowPlaying
import com.nicobrailo.astrodock.overlay.HomeButtonApps
import com.nicobrailo.astrodock.overlay.HomeButtonService
import com.nicobrailo.astrodock.presence.PortalLog
import com.nicobrailo.astrodock.presence.PortalPresence
import androidx.preference.PreferenceManager
import com.nicobrailo.astrodock.mqtt.Command
import com.nicobrailo.astrodock.mqtt.MqttSettings
import com.nicobrailo.astrodock.mqtt.StateReporter
import com.nicobrailo.astrodock.voice.Voice
import com.nicobrailo.astrodock.voice.VoiceSession
import com.nicobrailo.astrodock.weather.PlaceCache
import com.nicobrailo.astrodock.weather.WeatherClient
import com.nicobrailo.astrodock.weather.WeatherCondition
import com.nicobrailo.astrodock.weather.WeatherException
import com.nicobrailo.astrodock.weather.millisToNextHour
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.sign

// Drives the slideshow in R.layout.slideshow: picks pictures, loads them, moves
// between them and shows the overlays. Used by SlideshowActivity (the home
// screen) and by SlideshowDreamService (the screensaver).
//
// - Every Settings.slideSeconds it slides to the next picture.
// - When interactive, the picture follows the finger while swiping. Swiping
//   left (finger moving right to left) moves forward; swiping right moves back
//   through the last HISTORY_SIZE pictures, stopping at the oldest (see
//   PictureHistory). Swiping restarts the timer, which then keeps moving
//   forward from wherever the user left off.
// - The bottom left corner shows the time and a line about the picture (year
//   and place). Tapping that line expands it with more details. Tapping the
//   clock shows what the Portal is doing (see PortalState).
// - The bottom right corner shows what another app is playing, with controls,
//   so the device can play music while the pictures keep going (see
//   NowPlaying). It needs notification access, and stays hidden without it.
// - The top left corner shows the shortcuts other apps pinned (a web page from
//   Firefox) and the apps pinned from the app list (HomePins), so they are one
//   tap away, even from the screensaver, unless the Slideshow tab turns them
//   off.
// - If the user asked for it, the screen goes dark during the night hours
//   (see checkNight), a little after they last touched it.
// - While the screen is off, nothing moves or is fetched (see onScreen), and
//   when it comes back on the slideshow starts a new album.
//
// The picture on screen (cur) and its neighbours (prev, next) each have their
// own view, kept one screen width to either side, so a neighbour can slide in
// with the finger. The next picture is picked and loaded ahead of time
// (`upcoming`), so moving forward doesn't wait for the network.
//
// Everything here runs on the main thread. The host calls start() when the
// slideshow becomes visible and stop() when it isn't, and cancels `scope` when
// it's done.
class SlideshowController(
    private val context: Context,
    // The host's window, whose backlight is turned down during the night hours
    private val window: Window,
    private val root: View,
    private val scope: CoroutineScope,
    // The screensaver isn't interactive: any touch wakes the device instead
    private val interactive: Boolean,
    // Called on a tap: on the home screen, or in the screensaver just before it
    // ends (onScreensaverTouch)
    private val onTap: () -> Unit,
) {
    // One of the three picture views, the picture it shows and its metadata
    private class Slot(val view: ImageView) {
        var picture: AlbumPicture? = null
        var loaded = false
        var job: Job? = null
        var info: ImmichPictureInfo? = null // Null until fetched, or if that failed
        var infoJob: Job? = null
        val id: String? get() = picture?.id
        val loading: Boolean get() = job?.isActive == true
        val ready: Boolean get() = picture != null && loaded
    }

    // What is being shown, shared with the screensaver (or the home screen)
    private val state = SlideshowState.shared

    private val status: TextView = root.findViewById(R.id.status)
    private val pictureInfo: TextView = root.findViewById(R.id.picture_info)
    private val clock: View = root.findViewById(R.id.clock)
    private val debug: TextView = root.findViewById(R.id.debug)

    private var prev = Slot(root.findViewById(R.id.picture_a))
    private var cur = Slot(root.findViewById(R.id.picture_b))
    private var next = Slot(root.findViewById(R.id.picture_c))

    private var pickJob: Job? = null
    private var timerJob: Job? = null
    private var nightJob: Job? = null
    // Covers the pictures at night, while the screen is on but shouldn't be
    private val nightCover: View = root.findViewById(R.id.night_cover)
    private var dark = false
    // Over the cover: when the night rule will switch the screen off
    private val nightStatus: TextView = root.findViewById(R.id.night_status)
    // Over the pictures at night: what holds the rule off, and for how long
    private val nightPausedPanel: View = root.findViewById(R.id.night_paused_panel)
    private val nightPaused: TextView = root.findViewById(R.id.night_paused)
    private val nightPausedNow: View = root.findViewById(R.id.night_paused_now)
    // Keeps whichever of the two is up current
    private var nightStatusJob: Job? = null
    // When the night watch next checks (elapsedRealtime), for that countdown
    private var nextNightCheckAt = 0L
    // Between start() and stop(), which is when going dark and back is news for
    // the broker; the two of them report the rest
    private var started = false

    // What another app is playing. Only watched while the slideshow is visible.
    private val nowPlayingPanel: View = root.findViewById(R.id.now_playing)
    private val nowPlayingArt: ImageView = root.findViewById(R.id.now_playing_art)
    private val nowPlayingTitle: TextView = root.findViewById(R.id.now_playing_title)
    private val nowPlayingArtist: TextView = root.findViewById(R.id.now_playing_artist)
    private val nowPlayingPlay: ImageButton = root.findViewById(R.id.now_playing_play)
    private val nowPlaying = NowPlaying(context) { updateNowPlaying() }
    private var nowPlayingJob: Job? = null

    // The pinned shortcuts and apps, as icons. Only watched while the slideshow
    // is visible; the system says when a shortcut is pinned or removed, or an
    // app installed or removed. Apps are pinned in the app list, which is in
    // front meanwhile, so start() picks those up.
    private val shortcutsColumn: LinearLayout = root.findViewById(R.id.shortcuts)
    private val launcherModel = LauncherModel(context) { loadShortcuts() }
    private var shortcutsJob: Job? = null

    // Current temperature and sky, over the clock. Refreshed on the hour.
    private val weatherPanel: View = root.findViewById(R.id.weather)
    private val weatherIcon: ImageView = root.findViewById(R.id.weather_icon)
    private val weatherTemperature: TextView = root.findViewById(R.id.weather_temperature)
    private val weatherClient = WeatherClient()
    private val weatherPlaces = PlaceCache(context)
    private var weatherJob: Job? = null

    // Publishes what this device is doing to an MQTT broker, when that's set up
    private val reporter = StateReporter.get(context)
    private val reporterSource = if (interactive) StateReporter.HOME else StateReporter.SCREENSAVER
    private val announcement: TextView = root.findViewById(R.id.announcement)
    private var announcementJob: Job? = null
    private val onCommand: (Command) -> Unit = { carryOut(it) }
    // Whatever is wrong with the broker, in a corner of the home screen
    private val alert: TextView = root.findViewById(R.id.alert)
    private val onAlert: (String?) -> Unit = { showAlert(it) }
    // From the wake word to its answer (Voice)
    private val listening: View = root.findViewById(R.id.listening)
    private val listeningText: TextView = root.findViewById(R.id.listening_text)
    private val listeningFlash: View = root.findViewById(R.id.listening_flash)
    private var voiceShown: VoiceSession.Shown? = null
    private val onVoice: (VoiceSession.Shown?) -> Unit = {
        // The flash is for the wake word, not for what follows it
        showVoice(it, flash = it?.phase == VoiceSession.Phase.LISTENING && voiceShown?.phase != VoiceSession.Phase.LISTENING)
    }
    // What was last reported, so the same picture isn't republished every time
    // the overlay is redrawn
    private var reportedPhoto: String? = null

    // Shows what the Portal is doing, for debugging. Only while it's on screen.
    private val portalState = PortalState(context)
    private var portalStateJob: Job? = null

    // Whether the screen is on, while started. The screensaver can run with it
    // off (the system starts it so after a lock), and would otherwise carry on
    // fetching pictures nobody sees.
    private var screenOn = true
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onScreen(true)
                Intent.ACTION_SCREEN_OFF -> onScreen(false)
            }
        }
    }

    // Swipe state
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var velocityTracker: VelocityTracker? = null
    private var pageAnimator: ValueAnimator? = null

    init {
        // The neighbours' positions depend on the screen width
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!dragging && pageAnimator == null) setOffset(0f)
        }
        if (interactive) {
            nowPlayingPlay.setOnClickListener { nowPlaying.playPause() }
            root.findViewById<View>(R.id.now_playing_next).setOnClickListener { nowPlaying.next() }
            root.findViewById<View>(R.id.now_playing_previous).setOnClickListener { nowPlaying.previous() }
            // The rest of the panel opens the player, rather than falling
            // through to the slideshow, whose tap opens the app list
            nowPlayingPanel.setOnClickListener { openMediaApp() }
            pictureInfo.setOnClickListener {
                state.infoExpanded = !state.infoExpanded
                updatePictureInfo()
            }
            clock.setOnClickListener { toggleDebug() }
            nightPausedNow.setOnClickListener { startNightNow() }
            setUpTouch()
            // A touch in the dark only brings the pictures back, rather than
            // also opening the app list the user can't see yet
            nightCover.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    state.noteTouch()
                    setDark(false, COVER_TOUCH)
                }
                true
            }
        }
    }

    // Called when the slideshow becomes visible
    fun start() {
        // The settings may have changed while this wasn't on screen, and the
        // other slideshow may have moved on to another picture
        if (state.reloadSettings(context)) {
            pageAnimator?.cancel()
            for (slot in listOf(prev, cur, next)) bind(slot, null)
            setOffset(0f)
            // New server settings: the old ones' error says nothing about them
            reporter.setError(ERROR_IMMICH, null)
        }

        // For the next update, which may put the Portal's screensaver back
        UpdateReceiver.noteScreensaver(context)
        // A force stop drops the alarm the system had for us
        AlarmReceiver.schedule(context)

        // Before anything is reported, so a screen the Portal wakes at night
        // is reported as the dark screen it is, without a moment of "active"
        startNightWatch()

        // Settings may have been edited in the MQTT tab meanwhile
        reporter.applySettings()
        reporter.onSlideshowShown(reporterSource, shown = true, dark = dark)
        started = true
        // Commands go to whichever slideshow is on screen
        reporter.setCommandListener(onCommand)
        // Whatever was announced or ended while it wasn't on screen
        showAnnouncement()
        // Under way already, as when the screensaver hands over to the home
        // screen in the middle of it: no flash, which was for the wake word
        Voice.addListener(onVoice)
        showVoice(Voice.shown, flash = false)
        // The screensaver is what runs all night, with nobody looking, so it
        // isn't the place to complain about the broker
        if (interactive) reporter.setAlertListener(onAlert)

        nowPlaying.start()

        // Always cleared first, so turning the setting off takes them away
        showShortcuts(emptyList())
        if (state.settings?.showShortcuts != false) {
            launcherModel.start()
            loadShortcuts()
        }

        if (!state.isConfigured) {
            showStatus(context.getString(R.string.slideshow_not_configured))
            reporter.setError(ERROR_IMMICH, context.getString(R.string.slideshow_not_configured))
        }

        // These are only delivered to receivers registered in code
        context.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        if (screenOn) {
            resume()
        } else {
            // A screensaver started with the screen off: show what there is,
            // and wait for the screen to come on before anything else
            state.newAlbumWanted = true
            bindFromState()
        }
    }

    // Starts what only makes sense with the screen on: the timer and the
    // pictures it needs, and the panels that poll
    private fun resume() {
        // Sound stopping isn't reported, so the panel is re-checked now and then
        nowPlayingJob?.cancel()
        nowPlayingJob = scope.launch {
            while (true) {
                updateNowPlaying()
                delay(NOW_PLAYING_POLL_MILLIS)
            }
        }
        startWeather()
        if (debug.visibility == View.VISIBLE) startDebugUpdates()

        if (!state.isConfigured) {
            bindFromState()
            return
        }
        if (state.current == null) showStatus(context.getString(R.string.slideshow_loading))
        if (!startNewAlbum()) syncPictures()
        restartTimer()
    }

    // Stops what resume() started. Picks and loads already under way are left
    // to finish, being cheaper to keep than to fetch again.
    private fun pause() {
        nowPlayingJob?.cancel()
        weatherJob?.cancel()
        timerJob?.cancel()
        portalStateJob?.cancel()
    }

    // The screensaver can stay up with the screen off, and so, for a moment,
    // can the home screen before it is stopped. The night watch carries on
    // either way: it is what decides the screen is dark as it wakes.
    private fun onScreen(on: Boolean) {
        if (on == screenOn || !started) return
        screenOn = on
        Log.i(TAG, if (on) "Screen on: carrying on" else "Screen off: pausing")
        if (on) {
            resume()
        } else {
            state.newAlbumWanted = true
            pause()
        }
    }

    // Asked for once the screen has been off: a new album, as soon as there
    // are pictures to see (not under the night cover). Returns true if it
    // started one, having then already asked for its first picture.
    private fun startNewAlbum(): Boolean {
        if (!state.newAlbumWanted || !started || !screenOn || dark || !state.isConfigured) return false
        Log.i(TAG, "The screen was off: starting a new album")
        state.startNewAlbum()
        syncPictures()
        return true
    }

    // Moves to the new album's first picture once it has loaded, rather than
    // leaving the old album up for another slideSeconds
    private fun showNewAlbum() {
        if (!state.newAlbumPending || !next.ready || dark || !screenOn) return
        if (dragging || pageAnimator != null) return
        animateOffset(-root.width.toFloat()) { pageForward() }
        restartTimer()
    }

    // Called when it isn't visible any more. The pictures are kept, so coming
    // back shows the same one.
    fun stop() {
        // The home screen is stopped as the screen goes off, maybe before the
        // broadcast says so
        if (!screenOn || context.getSystemService(PowerManager::class.java)?.isInteractive == false) {
            state.newAlbumWanted = true
        }
        if (started) context.unregisterReceiver(screenReceiver)
        started = false
        reporter.onSlideshowShown(reporterSource, shown = false, dark = false)
        reporter.clearCommandListener(onCommand)
        reporter.clearAlertListener(onAlert)
        Voice.removeListener(onVoice)
        showVoice(null, flash = false)
        nightJob?.cancel()
        setDark(false, COVER_STOP)
        // A grace still running would otherwise keep its line, and its ticker,
        // going with nothing on screen
        nightStatusJob?.cancel()
        nightStatusJob = null
        nightPausedPanel.visibility = View.GONE
        nowPlayingJob?.cancel()
        nowPlaying.stop()
        launcherModel.stop()
        shortcutsJob?.cancel()
        weatherJob?.cancel()
        timerJob?.cancel()
        portalStateJob?.cancel()
        portalState.stop()
    }

    // ---- Shortcuts ---------------------------------------------------------

    private fun loadShortcuts() {
        shortcutsJob?.cancel()
        shortcutsJob = scope.launch {
            val apps = launcherModel.apps(HomePins(context).keys())
            showShortcuts((launcherModel.shortcuts() + apps).sortedBy { it.label.lowercase() })
        }
    }

    // Icons only, to keep them small over the pictures. The screensaver's views
    // never see a touch, so there onScreensaverTap finds the icon by its tag.
    private fun showShortcuts(shortcuts: List<HomeEntry>) {
        shortcutsColumn.removeAllViews()
        val density = context.resources.displayMetrics.density
        val size = (SHORTCUT_ICON_DP * density).toInt()
        val padding = (SHORTCUT_PADDING_DP * density).toInt()
        // A framework attribute: the screensaver has no AppCompat theme
        val ripple = TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId
        for (shortcut in shortcuts) {
            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(size + 2 * padding, size + 2 * padding)
                setPadding(padding, padding, padding, padding)
                setImageDrawable(shortcut.icon)
                contentDescription = shortcut.label
                tag = shortcut
                if (ripple != 0) setBackgroundResource(ripple)
                if (interactive) setOnClickListener { openShortcut(shortcut) }
            }
            shortcutsColumn.addView(icon)
        }
        shortcutsColumn.visibility = if (shortcuts.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openShortcut(entry: HomeEntry): Boolean {
        Log.i(TAG, "Opening the shortcut ${entry.label}")
        val opened = when (entry) {
            is PinnedShortcut -> launcherModel.launch(entry)
            is LauncherApp -> try {
                launcherModel.launch(entry)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "Can't launch ${entry.component}", e)
                false
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Can't launch ${entry.component}", e)
                false
            }
        }
        if (!opened) {
            // Removed since the column was built
            loadShortcuts()
            return false
        }
        // A shortcut, as for the media panel, goes by the user's choice and
        // the fixed list only: the detection reads an app's launcher entry
        val detected = (entry as? LauncherApp)?.wantsLightStatusBar ?: false
        if (HomeButtonApps(context).shouldShow(entry.packageName, detected)) {
            HomeButtonService.show(context)
        }
        return true
    }

    // ---- Weather -----------------------------------------------------------

    // Fetches the weather now and then again on every hour, for as long as the
    // slideshow is on screen. Open-Meteo asks for no key, so the only reason to
    // skip it is the user turning it off or not having said where the device is.
    private fun startWeather() {
        weatherJob?.cancel()
        val settings = state.settings
        if (settings == null || !settings.showWeather) {
            weatherPanel.visibility = View.GONE
            reporter.setError(ERROR_WEATHER, null)
            return
        }
        weatherJob = scope.launch {
            while (true) {
                updateWeather(settings)
                delay(millisToNextHour(Instant.now(), ZoneId.systemDefault()))
            }
        }
    }

    // The place is resolved on every round rather than once, which costs
    // nothing once it is cached and means a geocoder that was down when the
    // slideshow started is asked again an hour later, instead of never.
    private suspend fun updateWeather(settings: Settings) {
        val placeName = settings.weatherPlace
        // Names this device in the relay's list of recent clients
        val client = MqttSettings.load(context).topicPrefix.trimEnd('/')
        val current = try {
            val place = weatherPlaces.resolve(placeName, weatherClient)
            if (place == null) {
                // A name the geocoder doesn't know won't be found next hour
                // either; the settings screen says so under the field
                Log.w(TAG, "Weather: found no place called \"$placeName\"")
                weatherPanel.visibility = View.GONE
                reporter.setError(ERROR_WEATHER, "Found no place called \"$placeName\"")
                return
            }
            weatherClient.current(place, settings.weatherRelayUrl, settings.weatherRelayFallback, client)
        } catch (e: WeatherException) {
            // Nothing on screen depends on this, and the pictures are the
            // point, so a broker-style alert would be more noise than it is
            // worth: the panel just stays as it was, or stays hidden.
            Log.w(TAG, "Weather: ${e.message}")
            reporter.setError(ERROR_WEATHER, e.message.orEmpty())
            return
        }
        // Fell back to Open-Meteo: the panel is right, but the relay is broken
        reporter.setError(ERROR_WEATHER, current.relayError?.let { "Weather relay failed, used Open-Meteo: $it" })
        val weather = current.weather
        weatherTemperature.text = weather.temperatureText
        weatherIcon.setImageResource(iconOf(weather.condition))
        weatherPanel.visibility = View.VISIBLE
    }

    private fun iconOf(condition: WeatherCondition): Int = when (condition) {
        WeatherCondition.CLEAR -> R.drawable.ic_weather_clear
        WeatherCondition.PARTLY_CLOUDY -> R.drawable.ic_weather_partly_cloudy
        WeatherCondition.CLOUDY -> R.drawable.ic_weather_cloudy
        WeatherCondition.FOG -> R.drawable.ic_weather_fog
        WeatherCondition.RAIN -> R.drawable.ic_weather_rain
        WeatherCondition.SNOW -> R.drawable.ic_weather_snow
        WeatherCondition.THUNDERSTORM -> R.drawable.ic_weather_thunder
    }

    // ---- Pictures ----------------------------------------------------------

    // Shows the pictures the shared state holds, and picks whatever is still
    // missing (the first picture, and the one after the newest)
    private fun syncPictures() {
        bindFromState()
        ensurePick()
    }

    private fun bindFromState() {
        bind(cur, state.current)
        bind(prev, state.previous)
        bind(next, state.next)
        updatePictureInfo()
    }

    // Keeps picking until there's nothing left to pick. The shared state lets
    // only one pick run at a time, however many slideshows ask.
    private fun ensurePick() {
        if (pickJob?.isActive == true) return
        pickJob = scope.launch {
            while (true) {
                when (val result = state.pickAhead()) {
                    SlideshowState.PickResult.Picked -> {
                        reporter.setError(ERROR_IMMICH, null)
                        bindFromState()
                    }
                    SlideshowState.PickResult.Stale -> {}
                    SlideshowState.PickResult.Nothing -> return@launch
                    is SlideshowState.PickResult.Failed -> {
                        // onTimer() retries
                        showStatus(context.getString(R.string.slideshow_error, result.message))
                        reporter.setError(ERROR_IMMICH, result.message)
                        return@launch
                    }
                }
            }
        }
    }

    // Makes slot show picture (nothing if null), loading it and its metadata in
    // the background. Does nothing if it already shows (or is loading) that
    // picture.
    private fun bind(slot: Slot, picture: AlbumPicture?) {
        val id = picture?.id
        if (slot.id == id && (slot.loaded || slot.loading)) return
        slot.job?.cancel()
        slot.infoJob?.cancel()
        slot.picture = picture
        slot.loaded = false
        slot.info = null
        slot.view.setImageDrawable(null)
        val c = state.client ?: return
        if (id == null) return

        slot.infoJob = scope.launch {
            val info = state.metadata(id) ?: return@launch
            if (slot.id != id) return@launch
            slot.info = info
            if (slot === cur) updatePictureInfo()
        }

        val request = ImageRequest.Builder(context)
            .data(c.pictureUrl(id, ImmichPictureSize.PREVIEW))
            .httpHeaders(NetworkHeaders.Builder().set(ImmichClient.API_KEY_HEADER, c.apiKey).build())
            .size(ViewSizeResolver(slot.view))
            .build()
        slot.job = scope.launch {
            val result = SingletonImageLoader.get(context).execute(request)
            if (slot.id != id) return@launch
            when (result) {
                is SuccessResult -> {
                    slot.view.setImageDrawable(result.image.asDrawable(context.resources))
                    slot.loaded = true
                    if (slot === cur) status.visibility = View.GONE
                    if (slot === next) showNewAlbum()
                    // The server answers, so whatever went wrong before is over
                    reporter.setError(ERROR_IMMICH, null)
                }
                is ErrorResult -> {
                    // onTimer() retries
                    Log.w(TAG, "Can't load picture $id", result.throwable)
                    if (slot === cur) {
                        showStatus(context.getString(R.string.slideshow_error, result.throwable.message))
                        reporter.setError(ERROR_IMMICH, "Can't load picture $id: ${result.throwable.message}")
                    }
                }
            }
        }
    }

    // Puts the next picture on screen, once it has slid in. Requires next.ready.
    private fun pageForward() {
        if (!state.goForward()) return
        val old = prev
        prev = cur
        cur = next
        next = old
        afterPaging()
    }

    // Puts the previous picture on screen, once it has slid in. Requires prev.ready.
    private fun pageBack() {
        if (!state.goBack()) return
        val old = next
        next = cur
        cur = prev
        prev = old
        afterPaging()
    }

    private fun afterPaging() {
        setOffset(0f)
        if (cur.loaded) status.visibility = View.GONE
        syncPictures()
    }

    // Shows the metadata of the picture on screen, hiding the text while it
    // isn't known
    private fun updatePictureInfo() {
        val picture = cur.picture
        val info = cur.info
        reportPhoto(picture, info)
        val text = when {
            picture == null || info == null -> ""
            state.infoExpanded -> pictureDetails(picture, info)
            else -> pictureSummary(info)
        }
        pictureInfo.text = text
        pictureInfo.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        pictureInfo.setBackgroundResource(if (state.infoExpanded) R.drawable.status_background else 0)
    }

    private fun openMediaApp(): Boolean {
        val packageName = nowPlaying.openApp() ?: return false
        // Some apps leave no way back to the launcher (see HomeButtonService).
        // Only the user's choice and the fixed list count here: the automatic
        // detection needs the app's launcher entry, which LauncherModel reads.
        if (HomeButtonApps(context).shouldShow(packageName, detected = false)) {
            HomeButtonService.show(context)
        }
        return true
    }

    // The panel is only there while something is playing (or paused, so it can
    // be resumed). The screensaver shows it but has no working buttons: a touch
    // ends the screensaver instead.
    private fun updateNowPlaying() {
        val title = nowPlaying.title
        if (!nowPlaying.hasActiveMedia || title == null) {
            nowPlayingPanel.visibility = View.GONE
            return
        }
        nowPlayingPanel.visibility = View.VISIBLE
        nowPlayingTitle.text = title
        val artist = listOfNotNull(nowPlaying.artist, nowPlaying.album).joinToString(" - ")
        nowPlayingArtist.text = artist
        nowPlayingArtist.visibility = if (artist.isEmpty()) View.GONE else View.VISIBLE
        nowPlayingArt.setImageBitmap(nowPlaying.artwork)
        nowPlayingArt.visibility = if (nowPlaying.artwork == null) View.GONE else View.VISIBLE
        nowPlayingPlay.setImageResource(if (nowPlaying.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        nowPlayingPlay.visibility = if (interactive) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.now_playing_next).visibility = if (interactive) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.now_playing_previous).visibility = if (interactive) View.VISIBLE else View.GONE
    }

    // ---- Commands from MQTT -----------------------------------------------

    // Runs on the main thread. The screen commands are handled by the reporter;
    // these are the ones that belong to the slideshow.
    private fun carryOut(command: Command) {
        when (command) {
            Command.Next -> {
                onTimer()
                restartTimer()
            }
            Command.Previous -> {
                if (prev.ready) animateOffset(root.width.toFloat()) { pageBack() }
                restartTimer()
            }
            is Command.TransitionSeconds -> setTransitionSeconds(command.seconds)
            is Command.SetAlbumFilter -> setAlbumFilter(command.filter)
            Command.SettingsChanged -> settingsChanged()
            is Command.Announce, is Command.EndAnnouncement -> showAnnouncement()
            else -> Unit // Screen commands: the reporter deals with those
        }
    }

    // Changes the setting, so it sticks and the settings screen agrees
    private fun setTransitionSeconds(seconds: Int) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(Settings.KEY_SLIDE_SECONDS, seconds.toString())
            .apply()
        state.reloadSettings(context)
        restartTimer()
        Log.i(TAG, "Now ${seconds}s per picture")
    }

    // Chooses the albums the pictures come from. Like the transition time this
    // goes through the settings, so it sticks and the settings screen agrees.
    // Whatever is on screen may come from an album the new filter leaves out,
    // so the slideshow starts again from a freshly picked picture.
    private fun setAlbumFilter(filter: AlbumFilter) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(Settings.KEY_ALBUM_INCLUDE, filter.include)
            .putString(Settings.KEY_ALBUM_EXCLUDE, filter.exclude)
            .putString(Settings.KEY_ALBUM_FROM_YEAR, filter.fromYear.toString())
            .putString(Settings.KEY_ALBUM_TO_YEAR, filter.toYear.toString())
            .apply()
        if (state.reloadSettings(context)) {
            pageAnimator?.cancel()
            for (slot in listOf(prev, cur, next)) bind(slot, null)
            setOffset(0f)
            showStatus(context.getString(R.string.slideshow_loading))
        }
        syncPictures()
        restartTimer()
        reporter.refresh()
        Log.i(TAG, "Album filter: $filter")
    }

    // The MQTT broker changed the settings (config/ManagedConfig.kt): what
    // start() would pick up, picked up now. The night rule and its lines read
    // the settings on every check, so they need nothing.
    private fun settingsChanged() {
        if (state.reloadSettings(context)) {
            pageAnimator?.cancel()
            for (slot in listOf(prev, cur, next)) bind(slot, null)
            setOffset(0f)
            reporter.setError(ERROR_IMMICH, null)
            if (state.isConfigured) {
                showStatus(context.getString(R.string.slideshow_loading))
            } else {
                showStatus(context.getString(R.string.slideshow_not_configured))
                reporter.setError(ERROR_IMMICH, context.getString(R.string.slideshow_not_configured))
            }
        }
        showShortcuts(emptyList())
        if (state.settings?.showShortcuts != false) {
            launcherModel.start()
            loadShortcuts()
        }
        if (screenOn) {
            startWeather()
            if (state.isConfigured) syncPictures() else bindFromState()
            restartTimer()
        }
        reporter.refresh()
        Log.i(TAG, "Settings changed by the broker")
    }

    // Darkens the pictures and says where the request is, after a white flash
    // when the wake word was just heard, so it is noticed from across the room
    private fun showVoice(shown: VoiceSession.Shown?, flash: Boolean) {
        voiceShown = shown
        val on = shown != null
        if (shown != null) {
            listeningText.text = voiceText(shown)
            // What was said, or answered, can be a sentence
            listeningText.textSize = when (shown.phase) {
                VoiceSession.Phase.CHECKING, VoiceSession.Phase.LISTENING, VoiceSession.Phase.WAITING,
                VoiceSession.Phase.TRANSCRIBING -> VOICE_TEXT_SP
                else -> VOICE_SENTENCE_SP
            }
        }
        // Only the first stage fades in: the rest change the text in place
        if (on && listening.visibility == View.VISIBLE && listening.alpha == 1f && !flash) return
        listening.animate().cancel()
        listeningFlash.animate().cancel()
        if (flash) {
            listeningFlash.alpha = FLASH_ALPHA
            listeningFlash.visibility = View.VISIBLE
            listeningFlash.animate().alpha(0f).setDuration(FLASH_MILLIS)
                .withEndAction { listeningFlash.visibility = View.GONE }
        } else {
            listeningFlash.visibility = View.GONE
        }
        if (on) {
            // Already dark while zmw_homeboard checked the phrase: the flash
            // goes over it, rather than it going and coming back
            listening.alpha = if (flash && listening.visibility != View.VISIBLE) 0f else 1f
            listening.visibility = View.VISIBLE
            listening.animate().alpha(1f).setDuration(FLASH_MILLIS)
        } else if (listening.visibility == View.VISIBLE && started) {
            listening.animate().alpha(0f).setDuration(FLASH_MILLIS)
                .withEndAction { listening.visibility = View.GONE }
        } else {
            listening.visibility = View.GONE
        }
    }

    private fun voiceText(shown: VoiceSession.Shown): String = when (shown.phase) {
        // Dark only: no chime yet either, since it may not be the wake word
        VoiceSession.Phase.CHECKING -> ""
        VoiceSession.Phase.LISTENING -> context.getString(R.string.listening)
        VoiceSession.Phase.WAITING -> context.getString(R.string.voice_waiting)
        VoiceSession.Phase.TRANSCRIBING -> context.getString(R.string.voice_transcribing)
        VoiceSession.Phase.HEARD -> context.getString(R.string.voice_heard, shown.text)
        VoiceSession.Phase.ANSWERED -> shown.text.orEmpty()
        VoiceSession.Phase.FAILED -> when (shown.failure) {
            VoiceSession.Failure.NOT_SENT -> context.getString(R.string.voice_not_sent)
            VoiceSession.Failure.NOTHING_UNDERSTOOD -> context.getString(R.string.voice_nothing_understood)
            // The code, which says which part of the house is down
            VoiceSession.Failure.UNAVAILABLE -> context.getString(R.string.voice_unavailable, shown.text.orEmpty())
            else -> context.getString(R.string.voice_no_answer)
        }
    }

    // Shows the reporter's announcement, which it keeps while no slideshow is
    // on screen too, so this runs as the slideshow appears as well as when
    // the announcement changes
    private fun showAnnouncement() {
        announcementJob?.cancel()
        val now = SystemClock.elapsedRealtime()
        val shown = reporter.announcement?.takeIf { it.visibleAt(now) }
        if (shown == null) {
            announcement.visibility = View.GONE
            return
        }
        announcement.text = shown.message
        announcement.visibility = View.VISIBLE
        val until = shown.until ?: return
        announcementJob = scope.launch {
            delay(until - now)
            announcement.visibility = View.GONE
        }
    }

    // Tells the reporter which picture is on screen, once when it appears and
    // again when its metadata arrives
    private fun reportPhoto(picture: AlbumPicture?, info: ImmichPictureInfo?) {
        if (picture == null) return
        val key = "${picture.id}:${info != null}"
        if (key == reportedPhoto) return
        reportedPhoto = key
        // Needs the API key to fetch, but it says which picture this is
        val url = runCatching { state.client?.pictureUrl(picture.id, ImmichPictureSize.PREVIEW) }.getOrNull()
        reporter.onPhotoShown(picture.id, picture.album.name, url, info)
    }

    // Nothing on screen depends on MQTT, so a broker that can't be reached would
    // otherwise be invisible until someone read the log
    private fun showAlert(message: String?) {
        if (message.isNullOrBlank()) {
            alert.visibility = View.GONE
            return
        }
        alert.text = message
        alert.visibility = View.VISIBLE
    }

    private fun showStatus(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }

    // ---- Portal state overlay ----------------------------------------------

    private fun toggleDebug() {
        if (debug.visibility == View.VISIBLE) {
            debug.visibility = View.GONE
            portalStateJob?.cancel()
            portalState.stop()
        } else {
            debug.visibility = View.VISIBLE
            startDebugUpdates()
        }
    }

    private fun startDebugUpdates() {
        portalStateJob?.cancel()
        portalState.start()
        portalStateJob = scope.launch {
            while (true) {
                debug.text = portalState.describe(slideshowLine())
                delay(1000)
            }
        }
    }

    private fun slideshowLine(): String {
        val album = cur.picture?.album?.name ?: "none"
        val seconds = state.slideSeconds
        return "Slideshow: ${if (interactive) "home" else "screensaver"}, album $album, ${seconds}s per picture"
    }

    // ---- Screen ------------------------------------------------------------

    // Keeps the screen dark during the night hours. Switching it off isn't
    // enough on its own: while the Portal's camera sees someone, its presence
    // detection wakes the screen and starts the screensaver, and nothing an
    // app can reach stops that. Locking again on every wake made the pictures
    // blink on and off all night. So at night the slideshow is covered in
    // black with the backlight at its lowest, from the moment it appears, and
    // the screen is only switched off when that will stick, which is
    // ScreenControl.nightLockNow's decision: once the camera stops seeing
    // anybody, or, when the Portal's log can't be read, at most every
    // NIGHT_RELOCK_MILLIS. If somebody is still there, the wake that follows
    // is from black to black.
    private fun startNightWatch() {
        nightJob?.cancel()
        // Set before each check, since going dark starts the countdown at once
        nextNightCheckAt = SystemClock.elapsedRealtime() + NIGHT_FIRST_CHECK_MILLIS
        // Straight away, so a screen the Portal has just woken never shows a
        // picture; switching it off can wait for the first check
        checkNight(mayLock = false)
        nightJob = scope.launch {
            // Not straight away: someone who just walked in should have time to
            // touch the screen before it goes off again
            delay(NIGHT_FIRST_CHECK_MILLIS)
            while (true) {
                nextNightCheckAt = SystemClock.elapsedRealtime() + NIGHT_CHECK_MILLIS
                checkNight(mayLock = true)
                delay(NIGHT_CHECK_MILLIS)
            }
        }
    }

    private fun checkNight(mayLock: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val night = state.nightRuleApplies(context, now)
        setDark(night, COVER_RULE)
        // Also when the cover didn't change: a home screen woken by a touch on
        // the screensaver starts out uncovered, with the touch's grace to show
        syncNightStatus()
        if (!night || !mayLock) return
        // After a lock the system starts the screensaver with the screen still
        // off, and its checks carry on there: locking again would do nothing
        // but log a line every 30s all night
        if (context.getSystemService(PowerManager::class.java)?.isInteractive == false) return

        val portal = PortalLog.presence.takeIf { PortalLog.isReading }
        portal?.update(System.currentTimeMillis())
        if (!nightLockWanted(now)) return
        state.lastNightLockAt = now
        Log.i(TAG, "Night hours: turning the screen off (camera: ${portal?.verdict})")
        ScreenControl.turnScreenOff(context, ScreenControl.NIGHT)
    }

    // Whether a night check at `at` (elapsedRealtime, now or later) would
    // switch the screen off. The camera is taken as it is now, since its
    // reports can't be foreseen; the caller brings it up to date first.
    private fun nightLockWanted(at: Long): Boolean {
        val wallAt = System.currentTimeMillis() + (at - SystemClock.elapsedRealtime())
        val portal = PortalLog.presence.takeIf { PortalLog.isReading }
        val buttonWake = portal?.lastWake?.takeIf { it.cause == PortalPresence.WAKE_BUTTON }
        return ScreenControl.nightLockNow(
            sinceLastLockMillis = state.lastNightLockAt?.let { at - it },
            camera = portal?.verdict,
            sinceButtonWakeMillis = buttonWake?.let { wallAt - it.at },
        )
    }

    // Says, over the cover, that the night rule applies and when the next
    // check will switch the screen off, so a device that stays on at night
    // shows whether it's the rule or the lock that isn't working. A camera
    // that sees somebody holds the lock off for as long as it does, so then
    // there is no time to give.
    private fun updateNightStatus() {
        PortalLog.presence.takeIf { PortalLog.isReading }?.update(System.currentTimeMillis())
        val now = SystemClock.elapsedRealtime()
        val lockAt = generateSequence(maxOf(nextNightCheckAt, now)) { it + NIGHT_CHECK_MILLIS }
            .take(NIGHT_STATUS_CHECKS_AHEAD)
            .firstOrNull { nightLockWanted(it) }
        val countdown = if (lockAt == null) {
            context.getString(R.string.night_status_someone_seen)
        } else {
            val seconds = ((lockAt - now + 999) / 1000).toInt()
            context.getString(R.string.night_status_lock_in, seconds)
        }
        nightStatus.text = "$countdown\n${wakeCause()}"
    }

    // What last woke the screen or kept it on, for the night status: the
    // newest of the Portal's last wake, the last touch and the camera's last
    // report of somebody, which keeps a screen on without waking it, every
    // 30s for as long as they stay. Without the log a touch can't be put in
    // order with the rest, so nothing is guessed.
    private fun wakeCause(): String {
        val portal = PortalLog.presence.takeIf { PortalLog.isReading }
            ?: return context.getString(R.string.night_status_woken_unknown)
        val touchAt = state.lastTouchAt.takeIf { it > 0 }
            ?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it) }
        val events = listOfNotNull(
            portal.lastWake?.let { wake ->
                val cause = when (wake.cause) {
                    PortalPresence.WAKE_PRESENCE -> context.getString(R.string.night_wake_presence)
                    PortalPresence.WAKE_BUTTON -> context.getString(R.string.night_wake_button)
                    PortalPresence.WAKE_SCREENSAVER_END -> context.getString(R.string.night_wake_screensaver_end)
                    else -> context.getString(R.string.night_wake_app, wake.details)
                }
                Triple(R.string.night_status_woken, cause, wake.at)
            },
            touchAt?.let { Triple(R.string.night_status_woken, context.getString(R.string.night_wake_touch), it) },
            portal.lastSeenAt?.let { Triple(R.string.night_status_kept_on, context.getString(R.string.night_wake_presence), it) },
        )
        val (template, cause, at) = events.maxByOrNull { it.third }
            ?: return context.getString(R.string.night_status_woken_none)
        val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(WAKE_TIME_FORMAT)
        return context.getString(template, cause, time)
    }

    // Shows the night line that fits: over the cover, the countdown to the
    // lock; over the pictures, while a touch or an alarm holds the rule off,
    // what does and for how long, since a screen lit at night otherwise looks
    // like the rule failing. One ticker keeps either current, and carries on
    // across the cover going up or down.
    // Both lines are diagnostics, which the Slideshow tab can turn off.
    private fun syncNightStatus() {
        val diagnostics = state.settings?.nightDiagnostics != false
        val covered = diagnostics && dark
        val paused = diagnostics && !dark && state.nightPause(context) != null
        nightStatus.visibility = if (covered) View.VISIBLE else View.GONE
        nightPausedPanel.visibility = if (paused) View.VISIBLE else View.GONE
        if (!covered && !paused) {
            nightStatusJob?.cancel()
            nightStatusJob = null
            return
        }
        if (nightStatusJob?.isActive == true) return
        nightStatusJob = scope.launch {
            while (true) {
                tickNightStatus()
                delay(NIGHT_STATUS_TICK_MILLIS)
            }
        }
    }

    private fun tickNightStatus() {
        val now = SystemClock.elapsedRealtime()
        // The cover follows the rule within the second rather than at the next
        // check, up to 30s later: an alarm uncovers the pictures as it rings,
        // and the end of a grace covers them as its countdown reaches zero.
        // Switching the screen off is still left to the checks.
        if (dark != state.nightRuleApplies(context, now)) checkNight(mayLock = false)
        // checkNight may have stopped this ticker, when the diagnostics are off
        if (nightStatusJob == null) return
        if (dark) {
            updateNightStatus()
            return
        }
        val pause = state.nightPause(context, now)
        if (pause == null) {
            syncNightStatus()
            return
        }
        val seconds = ((pause.endsAt - now + 999) / 1000).coerceAtLeast(0)
        val left = "%d:%02d".format(seconds / 60, seconds % 60)
        nightPaused.text = context.getString(
            if (pause.cause == SlideshowState.PAUSE_ALARM) R.string.night_paused_alarm else R.string.night_paused_touch,
            left,
        )
    }

    // The night diagnostics' button: ends the touch or alarm grace, so the
    // cover goes up now rather than when the countdown runs out. Switching
    // the screen off is still left to the next check, which the line over the
    // cover counts down to.
    private fun startNightNow() {
        Log.i(TAG, "Night mode started from the button")
        state.endNightGrace()
        setDark(state.nightRuleApplies(context), COVER_BUTTON)
        syncNightStatus()
    }

    // Covers the pictures in black and turns the backlight down to its lowest
    // level, which on the Portal is dim but not off. `reason` is what the MQTT
    // report says changed it (SlideshowState.CoverChange).
    private fun setDark(on: Boolean, reason: String) {
        if (on == dark) return
        dark = on
        Log.i(TAG, (if (on) "Night hours: dark" else "Night hours: showing pictures") + " ($reason)")
        state.lastCoverChange = SlideshowState.CoverChange(on, reason, reporterSource, System.currentTimeMillis())
        nightCover.visibility = if (on) View.VISIBLE else View.GONE
        syncNightStatus()
        // A wake at night is only seen once the cover goes, so the new album
        // waits for that
        if (!on && startNewAlbum()) restartTimer()
        // Nobody can see a slideshow under the cover, so it isn't active
        if (started) reporter.onSlideshowShown(reporterSource, shown = true, dark = on)
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) NIGHT_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    // ---- Timer -------------------------------------------------------------

    // Moves forward every slideSeconds while the slideshow is visible. Restarted
    // after every swipe, so the user gets a full slide of time.
    private fun restartTimer() {
        timerJob?.cancel()
        if (!state.isConfigured) return
        val seconds = state.slideSeconds
        timerJob = scope.launch {
            while (true) {
                delay(seconds * 1000L)
                onTimer()
            }
        }
    }

    private fun onTimer() {
        // Nobody would see it, and it would only fetch pictures
        if (dark) return
        if (dragging || pageAnimator != null) return
        if (next.ready) {
            animateOffset(-root.width.toFloat()) { pageForward() }
            return
        }

        // The next picture isn't there: picking or loading it failed (or is
        // still running). Forget it and try again.
        if (next.loading || pickJob?.isActive == true) return
        state.dropUpcoming()
        bind(next, null)
        syncPictures()
    }

    // ---- Swiping and tapping -----------------------------------------------

    // Places the pictures: the one on screen shifted by offset pixels, and its
    // neighbours a screen width to either side of it
    private fun setOffset(offset: Float) {
        val width = root.width.toFloat()
        prev.view.translationX = offset - width
        cur.view.translationX = offset
        next.view.translationX = offset + width
    }

    // Slides the pictures from where they are to offset, then calls onDone
    // (unless cancelled)
    private fun animateOffset(offset: Float, onDone: () -> Unit) {
        pageAnimator?.cancel()
        val from = cur.view.translationX
        val width = root.width.toFloat().coerceAtLeast(1f)
        pageAnimator = ValueAnimator.ofFloat(from, offset).apply {
            // Shorter when there is less left to move
            duration = (PAGE_ANIMATION_MS * (abs(offset - from) / width)).toLong().coerceIn(80, PAGE_ANIMATION_MS)
            interpolator = DecelerateInterpolator()
            addUpdateListener { setOffset(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (pageAnimator === animation) pageAnimator = null
                    if (!cancelled) onDone()
                }
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility") // Swipes and taps on the whole screen
    private fun setUpTouch() {
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap()
                return true
            }
        })
        root.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            onSwipeTouch(event)
            true
        }
    }

    // The screensaver isn't interactive, so its views never see a touch, and
    // once it ends, the rest of the gesture can't move on to the home screen
    // underneath: acting on the touch there took a second tap. So the
    // screensaver passes its touches here, and ends only once the finger lifts,
    // after the gesture has done what it would have done on the home screen: a
    // tap opens the app list (or the player, on the media panel), and a swipe
    // moves to the neighbouring picture, which the home screen then shows. The
    // picture doesn't follow the finger meanwhile; the screensaver is about to
    // go anyway. Returns true once the screensaver should end.
    fun onScreensaverTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A touch in the dark only brings the pictures back
                if (dark) return true
                downX = e.x
                downY = e.y
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(e) }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(e)
                return false
            }

            MotionEvent.ACTION_UP -> {
                val tracker = velocityTracker ?: return true
                velocityTracker = null
                tracker.addMovement(e)
                tracker.computeCurrentVelocity(1000)
                val vx = tracker.xVelocity
                tracker.recycle()

                val dx = e.x - downX
                val dy = e.y - downY
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                when {
                    abs(dx) <= slop && abs(dy) <= slop -> onScreensaverTap(e)
                    abs(dx) > abs(dy) -> pageAtOnce(dx, vx)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                return true
            }

            // Another finger joining in changes nothing
            else -> return false
        }
    }

    private fun onScreensaverTap(e: MotionEvent) {
        val shortcut = (0 until shortcutsColumn.childCount)
            .map { shortcutsColumn.getChildAt(it) }
            .firstOrNull { e.lands(it) }
            ?.tag as? HomeEntry
        when {
            // The grace ends here; the home screen the screensaver hands over
            // to then starts out dark
            e.lands(nightPausedNow) -> {
                Log.i(TAG, "Night mode started from the button in the screensaver")
                state.endNightGrace()
            }
            shortcut != null && openShortcut(shortcut) -> return
            e.lands(nowPlayingPanel) && openMediaApp() -> return
            // Kept in the shared state, so the home screen shows it expanded
            e.lands(pictureInfo) -> state.infoExpanded = !state.infoExpanded
            else -> onTap()
        }
    }

    private fun MotionEvent.lands(view: View): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val bounds = Rect()
        return view.getGlobalVisibleRect(bounds) && bounds.contains(rawX.toInt(), rawY.toInt())
    }

    // The same decision as finishSwipe, without the animation
    private fun pageAtOnce(dx: Float, vx: Float) {
        if (!state.isConfigured || pageAnimator != null) return
        val width = root.width.toFloat()
        val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * FLING_VELOCITY_FACTOR
        val far = abs(dx) > width * PAGE_DISTANCE_FRACTION
        val flung = abs(vx) > minFling && sign(vx) == sign(dx)
        if (!far && !flung) return
        val forward = dx < 0
        if (!(if (forward) next else prev).ready) return
        Log.d(TAG, "Swipe ${if (forward) "forward" else "back"} in the screensaver")
        if (forward) pageForward() else pageBack()
    }

    private fun onSwipeTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                state.noteTouch()
                downX = e.x
                downY = e.y
                dragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(e) }
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(e)
                var dx = e.x - downX
                if (!dragging) {
                    val slop = ViewConfiguration.get(context).scaledTouchSlop
                    val horizontal = abs(dx) > slop && abs(dx) > abs(e.y - downY)
                    if (!horizontal || !state.isConfigured || pageAnimator != null) return
                    dragging = true
                    // Start moving from here, so the picture doesn't jump by the slop
                    downX += slop * sign(dx)
                    dx = e.x - downX
                }
                // Resist when there is nothing to move to
                val target = if (dx < 0) next else prev
                setOffset(if (target.ready) dx else dx / OVERSCROLL_RESISTANCE)
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) return
                dragging = false
                val tracker = velocityTracker ?: return
                tracker.addMovement(e)
                tracker.computeCurrentVelocity(1000)
                finishSwipe(e.x - downX, tracker.xVelocity)
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return
                dragging = false
                animateOffset(0f) {}
            }
        }
    }

    // Decides where a swipe that moved dx pixels and ended at velocity vx
    // (pixels per second) goes: to a neighbour, or back to the picture on screen
    private fun finishSwipe(dx: Float, vx: Float) {
        val width = root.width.toFloat()
        val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * FLING_VELOCITY_FACTOR
        val far = abs(dx) > width * PAGE_DISTANCE_FRACTION
        val flung = abs(vx) > minFling && sign(vx) == sign(dx)
        val forward = dx < 0
        val target = if (forward) next else prev

        if ((far || flung) && target.ready) {
            Log.d(TAG, "Swipe ${if (forward) "forward" else "back"}")
            if (forward) {
                animateOffset(-width) { pageForward() }
            } else {
                animateOffset(width) { pageBack() }
            }
        } else {
            animateOffset(0f) {}
        }
        restartTimer()
    }

    private companion object {
        const val TAG = "SlideshowController"
        // Where the errors the MQTT state lists come from
        const val ERROR_IMMICH = "immich"
        const val ERROR_WEATHER = "weather"

        // The flash when the wake word is heard, and the overlay fading in
        // and out
        const val FLASH_ALPHA = 0.8f
        const val FLASH_MILLIS = 300L
        const val VOICE_TEXT_SP = 56f
        const val VOICE_SENTENCE_SP = 40f

        // A swipe moves to the neighbour if it went this fraction of the screen
        // width, or was a fling
        const val PAGE_DISTANCE_FRACTION = 0.25f
        const val FLING_VELOCITY_FACTOR = 4
        const val PAGE_ANIMATION_MS = 300L
        const val NOW_PLAYING_POLL_MILLIS = 5000L
        const val SHORTCUT_ICON_DP = 48
        const val SHORTCUT_PADDING_DP = 8

        const val NIGHT_CHECK_MILLIS = 30_000L
        const val NIGHT_FIRST_CHECK_MILLIS = 20_000L
        const val NIGHT_STATUS_TICK_MILLIS = 1000L
        // Why the night cover last changed, as the MQTT report names it
        const val COVER_RULE = "rule"
        const val COVER_TOUCH = "touch"
        const val COVER_STOP = "stop"
        const val COVER_BUTTON = "button"
        val WAKE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        // Enough checks to see past the longest wait that isn't the camera,
        // the relock interval, which the button's grace is shorter than
        const val NIGHT_STATUS_CHECKS_AHEAD = (ScreenControl.NIGHT_RELOCK_MILLIS / NIGHT_CHECK_MILLIS).toInt() + 2
        // The lowest backlight level there is (1 of 255)
        const val NIGHT_BRIGHTNESS = 1f / 255
        // How much harder it is to drag when there is no picture to move to
        const val OVERSCROLL_RESISTANCE = 3f
    }
}

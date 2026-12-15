# astrodock

Android app for a Facebook Portal Go (Android 10, API 29, arm64, 1280x800, no
Google Play Services). It shows a full screen slideshow of random pictures from
an [Immich](https://immich.app) server. Tapping the slideshow opens a list of
apps to launch. It is the device's home screen: it declares `CATEGORY_HOME`,
and `tools/setup-device.sh` makes it the default, which the pinned shortcuts
(see `PinShortcutActivity`) depend on.

This file is the shared context for AI assistants (Gemini in Android Studio
reads `AGENTS.md`; Claude Code reads `CLAUDE.md`, which imports this file). Keep
it up to date when the design changes.

## Build, test, run

- `./gradlew assembleDebug`: build. `./gradlew testDebugUnitTest`: unit tests
  (JVM, no device needed).
- `adb install -r app/build/outputs/apk/debug/app-debug.apk` then
  `adb shell am start -n com.nicobrailo.astrodock/.SlideshowActivity`.
- `tools/push-config.sh [OPTION]...`: pushes the settings to the device and
  restarts the app, so they don't have to be typed on the touch screen
  (`--server-url`, `--api-key`, `--max-pictures`, `--percent`,
  `--slide-seconds`, the album filter's `--album-include`,
  `--album-exclude`, `--album-from-year`, `--album-to-year`, the weather's
  `--weather`, `--weather-place`, `--weather-relay` and `--weather-fallback`,
  and the broker's
  `--mqtt-host`, `--mqtt-port`, `--mqtt-audio-announce` and
  `--config-managed`,
  and the calls' `--calls-enabled`, which also grants or revokes the camera
  and the microphone, `--calls-allowed`, `--calls-auto-answer` and
  `--calls-auto-answer-seconds`;
  `--show` prints what the
  device has, `--help` lists them all). It reads the preferences file off the
  device and only replaces the settings it was given, so the rest are left
  alone, including the ones it knows nothing about (the screen tab and the rest
  of the MQTT one); `--reset` replaces the whole file instead. Android writes
  one setting per line, which is what makes editing it with `sed` and `awk`
  sound enough for this. Only works with debug builds, since it uses `run-as`.
- `tools/fake-call-peer.py`: a fake Portal for testing calls without a
  second one (`uv run tools/fake-call-peer.py --broker HOST:PORT call PREFIX`
  calls a device, `... listen` advertises itself and answers). It speaks the
  real protocol with real WebRTC (aiortc) and counts the frames it gets back.
  See `CALLING.md`.
- `tools/build-apks.sh [OUT_DIR]`: runs the unit tests, builds both APKs and
  leaves them in `~/Downloads` as `AstroDock-debug.apk` and
  `AstroDock-release.apk`, the names the Apps tab looks for in a GitHub
  release. Upload the debug one: `run-as` needs it, and so do the two scripts
  below. It prints each APK's sha256, which is what the Apps tab compares with
  the digest GitHub publishes. AGP signs a release build with the debug
  keystore too, since `app/build.gradle.kts` has no signing config; keeping
  that key is what lets an installed AstroDock be updated rather than removed
  first. GitHub only creates a release's `V<n>` tag when it is published, after
  the APKs are built, so the script reads the newest tag on `origin`
  (`git ls-remote`) and builds as the next number (`VERSION=<n>` overrides
  it), passing it to Gradle as `-PappVersion`: `versionCode` n, `versionName`
  "n". It prints the tag to give the release. Any other build is named after
  the newest tag it descends from, like `16-dev-3-gabc1234` (`-dirty` with
  uncommitted changes), with that tag's `versionCode`, so it is a downgrade
  next to a newer release, or one whose tag hasn't been fetched yet, and
  `adb install` only takes it with `-d`.
- `tools/force-uninstall.sh [PACKAGE]`: uninstalls the app. Needed because
  `adb uninstall` fails with `DELETE_FAILED_DEVICE_POLICY_MANAGER` once the
  user has granted the device admin: an active admin can't be uninstalled, and
  `dpm remove-active-admin` only removes an admin marked `testOnly`. The system
  does drop an admin whose receiver stops existing, so the script installs a
  component-less APK with the same package name over the app, then uninstalls
  that. It signs it with the debug keystore, so, like `push-config.sh`, it only
  works on debug builds. It also takes the predecessor
  (`com.nicobrailo.alauncher`) as an argument.
- If a screenshot is all white or black, the Portal's screen is probably off:
  `adb shell input keyevent KEYCODE_WAKEUP`.
- Logs: `adb logcat -s SlideshowActivity RandomAlbumPicker` (every swipe logs
  its direction).

Toolchain: AGP 9 with its built-in Kotlin support (there is no separate
`kotlin-android` plugin), Gradle version catalog in `gradle/libs.versions.toml`,
minSdk 28, Java 11. Views and XML layouts, not Compose. The Portal is
Android 10 (API 29), but nothing here needs more than API 28, so older
devices can run it too; the one API 29 call, `RoleManager`, is guarded (see
`SystemSettingsFragment.kt`). `./gradlew lintDebug` fails the build on a
`NewApi` error, so it is what says whether that is still true.

## Code map

All sources are in `app/src/main/java/com/nicobrailo/astrodock/`.

- `immich/ImmichClient.kt`: Immich REST client (OkHttp + `org.json`). Lists
  albums, lists an album's images (paginated `POST /search/metadata`), fetches
  a picture's metadata (`GET /assets/{id}`, including EXIF and people) and
  builds picture URLs. Every failure is an `ImmichException`. `AlbumSource` is the
  interface the picker uses, so tests can fake the server.
- `immich/AlbumFilter.kt`: which of the server's albums the slideshow uses, by
  name (comma separated globs, to keep and to leave out) and by the years its
  pictures were taken. It is all done here, on the album list, because Immich
  can't help: `GET /albums` only filters by an exact name or by ownership. The
  list already carries the name and `startDate`/`endDate` of every album, so
  filtering costs no extra request. Pure functions, unit tested.
- `immich/RandomAlbumPicker.kt`: decides which picture comes next (see below).
  Returns an `AlbumPicture`: the picture ID plus the album it came from. Albums
  its `AlbumFilter` doesn't keep are left out of the rotation.
- `PictureDescription.kt`: turns metadata into the slideshow's overlay text.
- `PictureHistory.kt`: the pictures the user can swipe back through.
- `Settings.kt`: settings stored in SharedPreferences: keys, defaults and valid
  ranges. Percent of each album and seconds per picture are sliders
  (`SeekBarPreference`), which store an int, so `load()` converts the string a
  text input would have left behind the first time it reads one.
- `SettingsActivity.kt` + `res/layout/activity_settings.xml`: settings in
  tabs: Slideshow, System, Apps and MQTT, changed by tapping only (swiping is off:
  ViewPager2 took half a second to settle, and the sliders drag sideways). The alarms and the calls (Portalcom) have apps
  of their own in the app list instead (`AlarmsActivity`, `CallsActivity`). The Slideshow tab is the
  preferences in `res/xml/preferences.xml`, whose keys must match
  `Settings.KEY_*`.
- `NightHoursPreference.kt` + `res/layout/preference_night_hours.xml`: the
  night hours as one `RangeSlider` with a knob for each end. It still stores
  them as the strings `night_start_hour` and `night_end_hour` the text inputs
  it replaced left behind, so `Settings.load()` didn't change. A night usually
  wraps past midnight, which two knobs on a 0 to 23 scale can't show, so the
  scale runs from 12:00 to 11:00 the next day (`NightHours`, unit tested), and
  the start knob then can't pass the end one; they stay at least an hour
  apart. The price is that a window including noon can't be set, and a stored
  one (from before, or pushed over adb) is shown as the defaults.
- `media/NowPlaying.kt` + `media/MediaListenerService.kt`: what another app is
  playing, and the controls for it, through `MediaSessionManager`. Reading it
  needs notification access, which is granted to the (otherwise empty)
  notification listener service; without it the panel stays hidden. On the
  Portal only adb can grant it, so `tools/setup-device.sh` does (see the
  platform notes); the System tab's button opens a screen that closes itself.
  The app reads the sessions once when it starts, so it has to be restarted
  after the grant.
  Apps leave stale sessions behind: Jellyfin keeps one that claims to be playing
  for days, and it ignores even the system's own pause. So a session claiming to
  play is only believed while `AudioManager.isMusicActive` is true (or it plays
  to another device), and such a session is skipped when choosing which one to
  show. A paused session is shown for 15 minutes, so it can still be resumed.
  Those 15 minutes are timed by `media/SessionActivity.kt` (unit tested), not
  by the session's own update time: that only says when the app last published
  a state, and Spotify publishes the same paused one again every few minutes,
  which kept the panel up for hours. So the clock only restarts when the state,
  position, queue item or title actually differs, or when the panel switches to
  another app. There is one clock for the process, so the handovers between the
  home screen and the screensaver don't restart it. A remote session (casting,
  or Spotify following another device over Connect) is treated like a local
  one, so the panel controls it too; only the `isMusicActive` check is skipped
  for it, since nothing is audible here.
  Sound stopping isn't reported, so the panel is also re-checked every 5s.
- `InstallAppsFragment.kt` + `apps/Installable.kt`, `apps/ApkInstaller.kt`: the
  Apps tab, which offers apps worth having on a Portal (it has no app store).
  `INSTALLABLE_APPS` is the catalogue; add entries there. An entry with an
  `apkUrl` (a URL that always serves the current release, as F-Droid publishes)
  is downloaded to the cache and handed to the system installer through a
  FileProvider; one without (most projects number their downloads per release)
  opens its download page in a browser instead. AstroDock itself is an entry
  too, and updates itself: an entry with a `githubRepo` reads that repository's
  latest release and offers the APK in it. Whether that APK is the one already
  running is settled by the sha256 GitHub publishes for it against the hash of
  the installed APK (`sameBuild`): a version name is inside the APK, where
  nothing short of downloading it would find it, and a tag only says anything
  as far as it's written like the version name, so the tag is compared with
  `BuildConfig.VERSION_NAME` only for a release old enough to have no digest.
  A locally built APK is never the published one, so on a development device
  this always offers the update. BatiDoorLink is the other such entry: a
  GitHub app that isn't installed yet reads the latest release when its
  button is tapped and downloads the APK in it, and the version shown, and
  the tag fallback, use the installed app's `versionName`, not AstroDock's
  `BuildConfig`. Which file it takes is decided by
  `githubAssets`, the names it prefers, read from the release rather than built
  into `apkUrl`, because `releases/latest/download/<name>` redirects to the
  newest release whether or not that release holds a file by that name, so a
  name that's wrong is only found out when the download 404s. `pickApkAsset`
  and `sameBuild` hold both decisions as pure functions, and are unit tested.
  An entry with a `versionFeed` (Firefox) is for a project that publishes its
  current version rather than a URL that serves it: Mozilla has no "latest"
  URL for Android (`download.mozilla.org` only knows the desktop builds), but
  `product-details.mozilla.org/1.0/mobile_versions.json` says the stable
  version under `version`, and the archive's path is made of it
  (`firefoxApkUrl`, arm64 only). The row reads the feed every time the tab is
  shown, since it is one small request, and compares it with the installed
  `versionName`: equal is up to date, anything else offers the download. The
  version must be digits and dots (`isPlainVersion`) before it goes in a URL,
  which also keeps a beta like `157.0b5` out. If the feed can't be read, the
  row offers what it would without it: open, or the download page.
  Keep a debug build first in the list: `tools/push-config.sh` and
  `tools/force-uninstall.sh` go through `run-as`, which a release build doesn't
  allow. Installing needs
  `REQUEST_INSTALL_PACKAGES` plus the user allowing "install unknown apps",
  which is asked for before downloading and is also listed in the System tab.
  A download and the install that follows hold a screen-bright wake lock
  (`ScreenControl.keepScreenOn`), because the screensaver would otherwise cover
  the installer's confirmation: a keep-screen-on window flag is no use once
  another app is in front. It is released when the fragment is resumed again
  (installed or cancelled), and has a 10 minute timeout as a backstop. The
  downloaded file is thrown away once its app is on the device, but not while
  the installer still has it: AstroDock counts as installed the whole way
  through updating itself, and deleting the file under the installer fails it
  with "There was a problem while parsing the package". Progress is reported
  from the download's own thread, so the fragment hops to the main thread
  before it touches the view.
- `weather/Weather.kt`, `weather/WeatherClient.kt`, `weather/PlaceCache.kt`:
  the current temperature and sky, over the clock. Open-Meteo
  (https://open-meteo.com) needs no account and no API key, and nor does its
  geocoder, so the only settings are the toggle, a place name and the relay.
  The weather is asked first of the house's weather relay (zmw_meteo_relay in
  zigbee2mqtt2web: one cache in front of Open-Meteo for every weather client in
  the house), at `<relay>/weather/<lat>/<lon>?client=<mqtt prefix>`; it answers
  with Open-Meteo's own JSON, so both are read the same way. The relay setting
  defaults to `http://10.0.0.10:4198/` and is an IP on purpose: Android doesn't
  use the house's own DNS, so a name like `weather.casa` doesn't resolve. Blank
  means no relay. `relayWeatherUrl` resolves `/weather/...` against it, so the
  address works with or without a slash or as its page (`.../index.html`). When
  the relay fails, Open-Meteo is asked directly if the fallback setting is on
  (the default); the panel is then right but the relay's failure still goes in
  the `weather` error of the state report, so a broken relay doesn't go
  unnoticed. The geocoder is always Open-Meteo's: the relay doesn't proxy it. The name is
  looked up once and kept in `PlaceCache` (its own preferences file, since it is
  derived from a setting rather than being one), and asked again only when the
  name changes, so the weather carries on while the geocoder is down. Text that
  is two numbers in range (`parseCoordinates`) is used as coordinates without
  asking anyone, for a house outside any town. The geocoder answers a bare
  ambiguous name with the most populous match (a plain "Springfield" is the one
  in Missouri) and understands "Springfield, Illinois" or "Paris, US", but not
  the same without the comma, which finds nothing; a name it doesn't know gets
  a reply with no `results` at all. That is why the Slideshow tab's summary is
  what the name was found as (`placeLabel`), looked up every time the screen
  opens, rather than what was typed.
  `conditionOf` folds the WMO 4677 code the server reports onto the seven
  `res/drawable/ic_weather_*.xml` icons, since hail, freezing drizzle and the
  rest of that vocabulary don't survive being drawn at 34dp; an unknown code is
  a cloud. `millisToNextHour` is what makes it refresh on the hour rather than
  an hour after the slideshow started, and works in the local zone because a
  few zones are offset by half an hour or three quarters of one. Both are pure
  and unit tested, as is `relayWeatherUrl`; only the fetch and the JSON are
  not.
- `mqtt/StateReporter.kt`, `mqtt/MqttSettings.kt`, `mqtt/Occupancy.kt`, `mqtt/DeviceState.kt` +
  `MqttSettingsFragment.kt`, `res/xml/mqtt_preferences.xml`: publishes what the
  device is doing to an MQTT broker, on the topics of the homeboard bridge
  (`~/src/homeboard/dbus-mqtt-bridge/README.md`): `availability` (online record,
  with the offline one preset as the last will, so a crash still reports; it
  was `state/bridge` until 2026-09-30, and zmw_homeboard only reads the new
  name, `+/availability`),
  `state/displayed_photo`, and `state`, which is ours rather than the spec's
  and replaces its `state/occupancy` and `state/slideshow_active` (the
  homeboard is to follow). All retained, QoS 0. It also subscribes to `<prefix>cmd/#` and carries out the
  commands that mean something here (`mqtt/Command.kt`): `ambience/next`,
  `ambience/prev`, `ambience/set_transition_time_secs` (`{"secs":n}`, saved as
  the slideshow setting), `ambience/announce` (`{"timeout":n,"msg":"..."}`,
  shown over the pictures; timeout 0 stays up, an empty message clears it) and
  `ambience/set_album_filter`
  (`{"name":"holidays-*,Pets","exclude":"Screenshots","from_year":2019,"to_year":2021}`,
  saved as the album settings; every field is optional and the payload replaces
  the whole filter, so `{}` shows every album again) go to
  whichever slideshow is on screen, while `presence/force_on` (a wake lock, 30
  min) and `presence/force_off` (device admin lock, so it needs "Turn the screen
  off" from the System tab) are handled by the reporter itself, because they
  must work with nothing on screen. So is `ambience/announce_audio`
  (`{"uri":"http://.../x.mp3","msg":"Dinner is ready","volume":40}`, only
  `uri` required), through
  `audio/AnnouncementPlayer.kt`: it downloads the file in full (20 MB cap), then
  plays it with transient audio focus, so music pauses rather than ducks. The
  volume is a percentage of the device's media volume, set for the length of
  the announcement and put back afterwards unless someone changed it
  meanwhile. A `volume` that is missing or not a number from 0 to 100 plays at
  40% rather than dropping the announcement.
  The MQTT tab's "Play audio announcements" switch (on by default) can turn
  them off; it is read as each command arrives rather than kept in
  `MqttSettings`, so switching it doesn't reconnect, and an announcement it
  stops is dropped with a log line and nothing on screen. The `availability`
  record says where it stands as `"announce_audio": true|false` (republished
  when it changes, like `calls`), which is how zmw_homeboard tells the devices
  that play audio from the ones that can't, and only sends it to those.
  Announcements play one at a time, under a partial wake lock, so they work
  with the screen off. When the sound starts, `msg` (or "Audio announcement in
  progress" without one) is shown like a text announcement with no timeout,
  and when it ends, `EndAnnouncement` gives it 10 more seconds. That only
  applies if it is still the announcement on screen, which the `owner` token
  settles: anything announced in the meantime is newer and stays. The
  reporter keeps the announcement (`mqtt/Announcement.kt`, unit tested), and
  each slideshow shows it as it appears, because another app can be in front
  meanwhile: the doorbell's camera opens while its ring plays, and the end of
  the ring used to be dropped with no slideshow to hear it, leaving the message
  up for good once the camera closed. One that can't be fetched or played says
  why as a 30s text announcement, which only shows if a slideshow is on screen
  before the 30s are up. Its own
  playback makes `AudioManager.isMusicActive` true, which `NowPlaying` takes as
  proof that a session claiming to play really is, so a stale session can show
  in the media panel for as long as an announcement lasts. The homeboard's renderer commands
  (`set_svg_overlay`, `set_render_config`, `set_embed_qr`, `set_target_size`)
  are logged and dropped. Retained commands are ignored: they arrive again on
  every reconnect, and acting on them would replay an old command.
  The `cmd/call/*` commands (`offer`, `ringing`, `answer`, `reject`, `hangup`) go to
  `CallRouter` (see `call/` below). They are the only ones sent at QoS 1, so
  `cmd/#` is subscribed at 1; the reporter also sends them to other devices
  (`sendCall`), and subscribes to `+/availability` to keep every device's
  record (`callablePeers`), which is the list of devices to call. Our own
  `availability` record says `calls: true` while calls are on, and is
  republished when that setting changes.
  `cmd/doorbell/ring` (`{"rtsp_urls":{"main":"rtsp://...","sub":"rtsp://..."}}`,
  from zmw_homeboard when the doorbell rings) goes to `DoorbellViewer` (see
  `doorbell/` below).
  The wake word goes to zmw_homeboard as two events, QoS 1 and not
  retained, tied together by an id the listener makes as it hears the
  phrase (a number, one more for each wake word, kept in `wakeword.xml` so
  it carries on counting after a restart, `WakewordSettings.nextRecordingId`): `<prefix>on_wakeword/triggered` as it is heard
  (`sendWakewordTriggered`: `{"id", "ts", "format": "wav", "sample_rate",
  "ww_score", "ww_trigger_audio_b64"}`, the trigger as below), for
  zmw_homeboard to check the phrase was really said: it transcribes the
  trigger and answers `cmd/voice/wakeword` (`{"id","accept","heard"}`), which
  `Voice.verdict` passes on to the listener (`ACTION_VERDICT`), and which the
  chime waits for (see `wakeword/` below); and `<prefix>on_wakeword/recording`
  (`sendUtterance`: `{"id", "ts", "format": "wav", "sample_rate",
  "duration_ms", "end", "audio_b64", "ww_trigger_audio_b64", "ww_score"}`,
  base64 because zmw's services drop anything that isn't JSON, 8s at most so
  under 350 KB, plus 85 KB for the trigger) with what was said after it,
  unless nothing was or the verdict was no. `ww_trigger_audio_b64` is the 2s before the phrase was
  heard, as a WAV of the same format, and `ww_score` the score it was heard
  at: the recording only starts after the phrase, so without them a false
  alarm can't be told from a real one (measured 2026-11-28/29: most
  recordings were false alarms in conversation, children and TV, and what set
  them off was lost). Either is null if it couldn't be had. The prefix in the topic is who asks, as
  zmw_homeboard takes the first topic level as the device's id. The replies
  come back as `cmd/voice/processing` (`{"id"}`, zmw_homeboard has it and
  is having it transcribed), `cmd/voice/transcription` (`{"id","text"}`) and
  `cmd/voice/result` (`{"id","msg"}`), which go to `Voice` (see `voice/`
  below). The
  `availability` record says `"voice": true` while the wake word is on.
  Nothing on screen depends on MQTT, so a broker that can't be reached would
  only show up in the log: the reporter therefore keeps an `alert` (the last
  thing that went wrong, null while it's fine) and the home screen shows it in
  a corner. Paho reports a connect that fails, but not one that never finishes:
  its `connectionTimeout` only covers opening the socket, so a port that
  accepts the connection and then says nothing (an HTTP server behind the wrong
  port number) hangs for ever with neither `connectComplete` nor `onFailure`.
  `watchConnect` gives it 20s and then drops the stuck client, which is also
  what lets the next `applySettings()` start a fresh one. Paho only reconnects
  by itself once it has connected at least once, so a first connect that fails
  waits for that call, which every `SlideshowController.start()` makes.
  The keepalive is 3 minutes, and its pings come from `mqtt/AlarmPingSender.kt`
  (a wakeup alarm, plus a partial wake lock until the broker answers) rather
  than Paho's own `Timer`: the Portal Go suspends its CPU with the screen off,
  even on mains power, the `Timer` then never fired, and the broker dropped
  both Gos and published their last will about once a minute all night
  (measured 2026-11-18 from the broker's recording; the Portal+ and the old
  Portal didn't). The cost of the long keepalive is that a device that
  vanishes only shows `offline` after up to 4.5 minutes.
  The home screen and the screensaver both make it as they appear, often
  while the first connect is still under way, so a client counts as current
  from `connect()` until it's replaced or given up on, connected or not, and
  a replaced one is stopped with `disconnectForcibly` (`shutDown`): `close()`
  refuses a client that is still connecting, which then connected anyway, and
  two clients with one client id kick each other off the broker every second
  or so for as long as the process lives. Measured 2026-09-29 after a rename. The photo payload follows the field names the homeboard's photo
  provider publishes (`immich_id`, `albumname`, `albumpath`, `filename`, `local_path`,
  `src_url`, `gps`, `reverse_geo`, `EXIF DateTimeOriginal`), so one renderer
  reads either device. Immich has no albums on disk, so `albumname` is the
  Immich album and the paths are the server's copy of the original;
  `reverse_geo` holds the place names already in the picture's EXIF, and
  nothing is looked up. `src_url` needs the API key to fetch.
  `state` is one record of everything else about the device, published only
  when some of it changes (never on a timer), with `ts` the time of the
  change. Unknown is `null` rather than left out:
  `occupancy` (`occupied`, `source`, `since` and `blind_reason`; see
  `presence/` below: from the Portal's camera, `source: "camera"`, while its
  log can be read, with `occupied: null` and why in `blind_reason`
  (`privacy`, `lens_covered`, `sleep`, `unknown`) while the camera can't see;
  otherwise a guess from the screen, see `Occupancy`, with `since` and
  `blind_reason` null; there's no `distance_cm`, having no mmWave sensor);
  `slideshow` (`active`: pictures visible, so the screen is on and the night
  cover isn't; `shown_in`, `home` or `screensaver`, the one that appeared
  last, since they hand over in either order; `night_cover`; and
  `album_filter` in the field names `set_album_filter` takes);
  `screen` (`on`, `since`, `screensaver`, the last of which is any
  screensaver, the Portal's too, and `wanted` plus `wanted_reason`: what the
  app wants the screen to be, `null` when it leaves it to the Portal, which is
  most of the time. `on` for `force_on`, `install`, `call` or `alarm`, `off` for `force_off`
  until the screen next comes on, or `night` while the night rule applies.
  `DeviceState.screenWish` holds the order, unit tested. Comparing it with
  `on` shows the Portal waking a screen we want off; and, from the Portal's
  log while `PortalLog` reads it, null otherwise, `portal_state`
  (`AMBIENT`, `STANDBY`, `SLEEP`, see `Presence.md`), and `last_wake` and
  `last_sleep`, each `{cause, at, details, by}`: the cause is `presence`,
  `button`, `screensaver_end` or `app` for a wake, and `timeout`, `button`,
  `lock` or `other` for a sleep, `details` the power manager's own words,
  and `by` is `night` or `force_off` for a lock of ours (`ScreenControl`
  records each `lockNow()` with its reason), null for anything else);
  `call` (`state`: `idle`, `outgoing`, `incoming` or `in_call`; `with`, the
  other device's prefix; `since`);
  `alarm`, how the last alarm went (`AlarmRinger.lastOutcome`, kept in the
  alarms' preferences file so it outlives the process, null before the first:
  `id`, `time`, `app`, `play`, `rang_at`, `warmup`, `had_session`, `path`,
  `result`, `reason`, `playing_after_s` and `nudges`; `result` is null while
  it rings, then `playing`, `silent`, `failed`, `elsewhere` or
  `alarm_sound`; see `alarm/` below);
  `night`, the night rule taken apart (`SlideshowState.nightRule`), so a
  screen lit at night says why from the record alone: `applies`, and each
  condition (`settings_loaded`, false until a slideshow has loaded the
  settings in this process; `enabled`, `start_hour`, `end_hour`, `zone`,
  `in_hours`, `admin`, `touch_grace` with `last_touch_at`, `alarm_grace`
  with `last_alarm_at`, and `grace_ended_at`, the last time the "Start night
  mode now" button ended both graces), and `cover_change`, the last time a
  night cover went up or down (`cover`, `reason`: `rule`, `touch` on the
  cover, `button` for that button or `stop` for the slideshow going away,
  `shown_in`, `at`), which tells a cover
  dropped while the rule still applied from a rule that stopped applying;
  `config` (what the broker set and what of it couldn't be used, see
  `MANAGED.md`);
  `errors` (`[{source, message}]`, `immich`, `weather`, `presence` and
  `config`, cleared once they work again); `battery` (level, status, plugged, health, technology,
  temperature and voltage; `null` on a Portal without one); `wifi_rssi`;
  `light_lux`; and `app` (version, and `started_at` and `device_booted_at` as
  timestamps, so uptime doesn't change the record).
  The sensors would republish on every flicker, so a reading only replaces the
  published one once it moves far enough (`DeviceState.significant`: 5 dBm,
  and 5 lx and a quarter, since a dark room reads anything from 0 to 3 lx
  second to second), and the battery's temperature and voltage likewise.
  Changes are gathered for 300ms before publishing, because the handover
  between the home screen and the screensaver is several in a few
  milliseconds, the ones in between saying nothing is on screen. Some
  changes come with nothing to report them (a hold timing out, the screen
  staying on long enough to mean presence, the night starting or ending,
  a touch's grace running out), so each publish works out when the next of
  those is due and looks again then. The night rule itself is
  `SlideshowState.nightRuleApplies`, shared with the slideshow, since the
  report has to know with nothing on screen. There is no switch for
  any of it: a device with a broker host reports to it, which the other
  devices and zmw_homeboard rely on, and a blank host means no MQTT. The topic prefix and the client id default
  to the name the device was given at setup, sanitised for topics (e.g.
  `portaloft-portal/`): "astrodock" is the software, the unit is the Portal.
  The Portal's setup keeps that name only as the Bluetooth name (the secure
  `bluetooth_name`, with " Portal" added to what was typed), and the global
  `device_name` is just the model, `PortalGo` on every one of them, so
  `MqttSettings.systemName` reads the Bluetooth name (`BluetoothAdapter`, then
  the setting) and only falls back to `device_name`. Each device needs its own
  prefix, or they overwrite each other's retained topics, so before connecting
  (`checkPrefix`) the reporter reads the retained `availability`, on a
  connection of its own with no last will, and if it holds another
  `machine_id` it stays off the broker and shows why in the alert corner. It
  doesn't try those settings again until they change or the app restarts.
  That check subscribes to `<prefix>#`, so it also sees everything else
  retained there, and once the prefix is ours, the first connect clears what
  we don't publish by publishing an empty retained message to each: MQTT
  can't delete by wildcard. Only `state`, `availability`, `state/...` and
  `cmd/...` are cleared (`RetainedTopics`, unit tested; that is what removes
  an older version's `state/bridge`), because a prefix like `home/` also
  matches another device under `home/kitchen/`; the three topics we publish
  are left to be replaced. It stops listening 300ms after the last retained
  message, or after 2s if there are none. A rename clears the old prefix
  too: every connect stores the broker and prefix it published under
  (`MqttSettings.notePublished`), and a check that finds a different prefix
  stored for the same broker also reads the old one and clears our topics
  there, unless its `availability` now belongs to another device. That
  matters because the old connection closes cleanly, so its last will never
  fires and the old `availability` would say online for ever. A prefix on
  another broker is left alone. Measured 2026-09-29: portaloft to
  portaloft-test and back, each leaving the old prefix empty. An
  empty record is free: `mosquitto_pub -r -n -t <prefix>availability` hands a
  prefix over. `machine_id` is `ANDROID_ID` (a generated UUID only without
  one), because it has to survive a reinstall: a device with a new id would
  find its own old record and refuse its own name. When testing it, stop the
  app before publishing a fake record: its last will replaces the fake when
  the process dies.
  `mqtt/StateBroadcast.kt`: the `state` record also goes out on the device,
  for what works alongside AstroDock outside its main process (the wake word
  listener, in `:wakeword`) and any app signed with the same key, as a
  broadcast (`com.nicobrailo.astrodock.action.STATE`, the JSON in the extra
  `state`) every time it is published, whether or not MQTT is set up; that is
  why `applySettings()` watches the screen and sensors before it looks at the
  broker settings. It is the whole record rather than events, so a listener
  that starts late or misses one is never left with a stale picture: it sends
  `action.REQUEST_STATE` to the package as it starts, and
  `StateRequestReceiver` answers with the record as it is now. Both need the
  signature permission `com.nicobrailo.astrodock.permission.STATE`, since
  whether somebody is in the room is nobody else's business.
- `config/`: settings set by the MQTT broker, which `MANAGED.md` describes
  in full (keep it up to date). zmw_astrodock_config publishes a document,
  retained, to `<prefix>config`, and while the MQTT tab's "Config managed by
  the MQTT broker" (`config_managed`) is on, `ManagedConfig` writes it into
  the same preferences the settings screens write, so nothing that reads a
  setting changed. `ConfigKeys` is the list of what can be set: section and
  name in the document, preference key, type and range; the broker
  connection and the alarms are not in it. `ConfigCheck` (pure, unit tested)
  checks a document against it: a section left out isn't managed, a key left
  out keeps the device's value (`missing`), a key not known is ignored
  (`unknown`), a bad value isn't applied (`invalid`), and all of it is
  reported in the `state` record's `config`. The payload's hash is kept, so
  the copy each reconnect brings changes nothing; `StateReporter` applies a
  new one at once (`configApplied`: the slideshow on screen gets
  `Command.SettingsChanged`), and `applySettings()` is where turning the
  switch on or off takes effect. The wake word's settings go to wakeword's
  `ConfigReceiver`, in `:wakeword`, which writes its own file, since that
  process caches it. Managed settings are hidden on the device's screens, with
  a note saying so (`ManagedConfig.managedPrefs`, and
  `WakewordSettings.managedKeys`).
- `SystemSettingsFragment.kt`: the System tab. At the top, a list of what is
  missing and what doesn't work without it (each `Item`'s `missing`), then a
  note to run `tools/setup-device.sh`, which grants all of it; "Everything is
  set up" when nothing is. Below, one item per thing the app needs from the
  system, with a tick once it's granted, and while it isn't, a button that
  opens the system dialog. Granted items have no button, and nor do `adbOnly`
  ones, whose system screen can't grant them: the secure settings grant
  everywhere, and on a Portal (`Build.MANUFACTURER` "Facebook") the device
  admin and notification access too, and the home screen on a Portal without
  the role dialog (see the platform notes on the Android 9 Portal).
  These intents must be started **for a result** (`systemDialog.launch`): the
  role dialog identifies the caller that way and closes immediately otherwise.
  That dialog is the only thing in the app that needs API 29 (`RoleManager`),
  so `homeRoleIntent` returns null below that and the home screen settings,
  where the user picks the launcher by hand, are opened instead. An `Item` with
  an `action` instead of an `intent` is one the app can set itself, and its
  button runs that and rebuilds the list rather than opening anything: high
  contrast text, and the camera and microphone for calls, which are runtime
  permissions and so are asked for in a permission dialog rather than a
  settings screen. They are only listed as missing while calls are on.
- `TextContrast.kt`: the `high_text_contrast_enabled` switch behind that item.
  It is a secure setting, so it needs the adb grant for
  `WRITE_SECURE_SETTINGS` and does nothing without it, which is why the System
  tab shows the two next to each other. It is the only thing that grant is for.
- `call/`: calls between Portals, over the MQTT broker, with WebRTC; the
  protocol, the connectivity and how a call behaves are in `CALLING.md`,
  which is what to keep up to date when any of that changes. The call runs
  in its own process (`:call`), so a crash in WebRTC's native code doesn't
  cost AstroDock the home screen (measured: it doesn't). `CallRouter` (main
  process) takes or refuses an offer (`Calls.refusal`: off, not on the allow
  list, privacy mode, no camera or microphone or the lens covered, night,
  busy; the Portal's two from `PortalLog`), wakes the device, and starts
  `CallActivity` (`:call`), which rings an incoming call (the router sends
  the caller `ringing` once it's up) until someone taps Answer, or, when
  answering by itself, for the delay set in the Portalcom app with a
  countdown, counted only while the call can be seen (the hang up button
  declines it then, a `reject` with `declined`; 45s unanswered is a
  `reject` with `no_answer`). The router reads that setting and hands it
  over in the intent, since `:call` would read a stale copy of the
  preferences. Then it does the media (`CallMedia`) and nothing else: everything it sends goes through `CallSignalService` (main process,
  a bound service with a Messenger, see `CallIpc`), since the main process
  holds the only MQTT connection. **Nothing in `:call` may touch
  `StateReporter` or `SlideshowState`**: they'd be second copies, and a second
  `StateReporter` is a second client with our client id. The activity holds
  the screen on with its window flag, and hangs up 3s after it stops being
  in front. `Calls.kt` holds the rules as pure functions, unit tested.
  `CallSettings` is whether calls are on (off by default), who may call,
  and whether to answer by itself and after how long (on, 3s), edited in
  the Portalcom app: `CallsActivity.kt` + `res/layout/activity_calls.xml`,
  a launcher activity of ours in the app list like the Alarms app (its own
  icon, `res/mipmap-*/ic_calls.png`, made from `portalcom.webp`, and its own task), in the main
  process. It has those settings (the delay a 0 to 10s slider, greyed out while
  answering by itself is off), a red line and an "Allow" button while
  calls are on without the camera or microphone (turning calls on asks for
  them), and, while calls are on, a button per device that takes calls,
  looked at again every 2s while on screen. Switching calls on or off
  applies at once (`StateReporter.applySettings`, which republishes the
  availability record). Tapping a device places the call and closes the
  screen, so hanging up returns to the slideshow. There are no ICE servers:
  every device is on the same network.
- `doorbell/`: shows the door when the doorbell rings. zmw_homeboard sends
  `cmd/doorbell/ring` with the door camera's RTSP streams by name;
  `Doorbell.pickStream` (unit tested) takes `sub`, then `main`, then any
  other, since the sub stream is what BatiDoorLink was tested with on a
  Portal. `DoorbellViewer` wakes the screen and starts BatiDoorLink
  (`../BatiDoorLink`, `com.nicobrailo.batidoorlink`) with an `ACTION_VIEW` of
  that URL, from the background as calls are (SYSTEM_ALERT_WINDOW), and wakes
  again while a screensaver covers it, as `CallRouter` does. Its wake lock
  lasts 15s; BatiDoorLink keeps the screen on itself while it plays. The URL
  carries the camera's password, so it is never logged. Without BatiDoorLink
  or a stream, the ring is a 60s text announcement, which only shows over a
  slideshow, if one is on screen within the minute. It ignores night hours and the call settings: someone is at the
  door either way.
- `alarm/`: alarms that start a media app, edited in the Alarms app:
  `AlarmsActivity.kt`, a launcher activity of ours with its own label and
  icon (`res/mipmap-*/ic_alarms.png`, made from `alarm.webp`), which `LauncherModel` lets
  through into the app list while leaving out the rest of this package, and
  whose long-press menu has no uninstall or home button, these being
  AstroDock's. It has a task of its own (`taskAffinity`): sharing the home
  screen's, a launcher's start only brought the home screen to the front
  (measured on a Portal+, 2026-10-04). It holds `AlarmsFragment.kt` +
  `res/layout/fragment_alarms.xml`, `item_alarm.xml`, `dialog_alarm.xml` and kept as JSON in their own preferences file
  (`AlarmStore`). An `Alarm` is a time, days (none means once, after which it
  switches itself off), an app (none means the alarm sound alone), what to
  play (a URI and its name, empty for whatever the app played last), shuffle,
  a media volume and how long until it turns itself off. What to play is picked from a list rather than typed:
  `RecentPlaylists` notes every playlist, album, artist or show an app is seen
  playing from, with its name, from the session's metadata (Spotify's
  `com.spotify.music.extra.CONTEXT_URI` and `CONTEXT_TITLE`; nothing else is
  known to say), most recent first, 30 at most. `NowPlaying` notes it on every
  session change while a slideshow is up, and the editor as it opens, where
  the one playing now is marked and preselected for a new alarm. So the way
  to set an alarm to a playlist, a daily mix included, is to play it here
  once. Only links that play when opened (`PlayRequest.playsWhenOpened`) are
  noted, so not the liked songs, a radio or a single track. `merge` and
  `playlist` are pure and unit tested. `AlarmSchedule` (pure, unit tested) works
  out when each rings, in the local zone so 08:00 stays 08:00 across summer
  time, and which alarms a wake-up was for. `AlarmReceiver` keeps one
  `setAlarmClock` for the soonest of them, set again after it rings, on every
  edit, on boot, on the clock or zone being set, after an update, and whenever
  a slideshow appears (a force stop drops it).
  `AlarmRinger` (main process) rings one: it wakes the screen with a 5 minute
  hold (`ScreenControl`, so MQTT reports it), and since a screen that was off
  wakes into a screensaver that only a second wake ends, it watches for
  `DREAMING_STARTED` from before the first and wakes again while one is up;
  an app opened under a screensaver never plays. It sets the media volume
  to the lowest audible step and, once the music plays here, raises it to the
  alarm's over a minute (`VolumeRamp`, pure and unit tested: a staircase, the
  stream having 18 steps on a Portal+), stopping if anyone changes the volume
  meanwhile; the music carries on at it afterwards. Music already playing
  here when the alarm rings is somebody listening, so its volume is left
  alone; if the music doesn't play here after all, the volume is put back.
  It shows "Alarm 08:00: Spotify"
  over the pictures (`StateReporter.announce`), and has `MediaStarter` start
  the app. Spotify following another device over Connect (a remote session)
  is left alone while it plays there, since somebody is listening, and the
  alarm sound plays instead ("Spotify is playing on another device"); paused
  there, it is told to play from here, which moves it here (`pullHere`).
  While it isn't heard it is asked again every 10s (`MediaStarter.nudge`),
  paused first if its session claims to be playing already (`forcePlay`,
  which the resume path uses too), since such a session may take Play as
  nothing to do.
  If it isn't audibly playing on this device within 30s (remote playback
  doesn't count, unlike in the media panel), or couldn't be started,
  the device's alarm sound plays on the alarm stream at the device's alarm
  volume, looped, until the slideshow is touched (`SlideshowState.noteTouch`
  calls `AlarmRinger.silence`) or for 10 minutes, with why on screen. An
  alarm turns itself off once its `stopAfterMinutes` are up (30 by default,
  0 never, timed from the ring by a child of the ring's coroutine, so a new
  alarm cancels it): the alarm sound stops and the music it started is
  paused (`MediaStarter.pause`) if it still plays here. Music that was
  already playing when it rang isn't the alarm's, so it is left alone. An
  alarm holds the night rule off for 30 minutes (`SlideshowState.noteAlarm`),
  like a touch does for 5, but isn't a touch, so the stuck-camera check
  doesn't count it as somebody seen.
  A minute before an alarm for an app in `Warmup.APPS` (Spotify only), a
  second system alarm (`setExactAndAllowWhileIdle`, so no alarm icon for the
  wrong time) has `AlarmWarmup` open that app and press Home once its session
  is up, under a partial wake lock. Spotify's process is usually killed
  overnight, and a Play key from the background is a poor way to start it.
  Opening it shows it on screen, so `Warmup.skipReason` (pure, unit tested)
  skips it during a call, while music plays, while its session is already
  there, and while somebody uses the device: the screen on with another app
  in front, or a touch on the slideshow in the last 2 minutes. What it did is
  the `alarm` record's `warmup`. Untested on a device so far: whether Spotify
  opened with the screen off starts its session.
  `MediaStarter` does what Spotify allows, which is less than its session
  advertises (see the platform notes): a URI the app has an activity for is
  opened there (`PlayRequest.viewUri`, which turns a Spotify playlist, album,
  artist or show into its `spotify:...:play` link, the form that plays and
  not only shows), and `AlarmRinger` presses Home once the music plays, if
  AstroDock is the home app. Anything else goes through the app's media
  session: an app with no session (its process gone) is first woken with a
  Play key sent to its own media button receiver, which resumes what it
  played last, from the start of the song (`seekTo(0)`, unless it was
  already playing here, somebody listening). Shuffle goes through the
  session too, with the compat
  library's `MediaControllerCompat` (`androidx.media`), since the framework's
  controls have no shuffle; after a link it waits for the music, because
  Spotify sets each playlist's own shuffle as it loads it, then skips once so
  the first track is a random one. `PlayRequest.parse` (unit tested) turns
  what was typed into a request: empty is resume, an `open.spotify.com` link
  becomes its `spotify:` URI, any other URI is a URI, anything else is a
  search (which Spotify ignores); the editor only stores empty or a noted
  URI now, but alarms from the version that took a typed link still parse. Reading sessions needs notification access;
  without it the Alarms app says so in red, and an alarm can only wake the app
  or open its link. `tools/push-config.sh` doesn't handle alarms.
- `voice/`: a request from the wake word to its answer, as the slideshow
  shows it over the pictures. `VoiceSession` (pure, unit tested) is its
  stages: checking (dark, no words, while zmw_homeboard checks the phrase
  was really said, with a 6s backstop), listening ("I'm listening…", after a
  white flash, over the dark if it was checking), waiting ("…")
  once the recording is sent, transcribing ("Transcribing…", once
  zmw_homeboard says it has it, which starts the 15s wait again), heard (what zmw_speech_to_text understood, in
  quotes), answered (the result) and failed ("Voice commands are
  unavailable" with the code when the wake word couldn't be checked,
  "Can't reach the assistant"
  with no broker connection, "No answer from the assistant" after 15s
  without a reply, "Sorry, I didn't catch that" for an empty transcription).
  Each has a deadline after which the overlay goes; a transcription with no
  result after it goes quietly after 10s, since there may be no result to
  wait for. Replies to any request but the one on screen are dropped, so a
  slow one can't land on the next. The deadlines are `elapsedRealtime()`,
  so `Voice` posts them as delays, not with `Handler.postAtTime`, which
  takes `uptimeMillis()`: that one stops while the CPU sleeps, which a
  Portal Go does with the screen off, so the two clocks drift hours apart
  and a transcription stayed on screen for good (2026-11-29). A delay
  pauses while the CPU sleeps too, so reading `Voice.shown` expires a stage
  whose deadline has passed. `Voice` holds the one session for the
  process, since the home screen and the screensaver hand over in the middle
  of it, and `VoiceReceiver` takes the listener's broadcasts: listening, the
  recording (which `StateReporter.sendUtterance` publishes and then deletes;
  `sendWakewordTriggered` tells of the wake word as listening starts),
  and the settings changing.
- `UpdateReceiver.kt`: puts things back after the app is updated
  (`MY_PACKAGE_REPLACED`), since an update from the Apps tab has no adb to
  run `tools/setup-device.sh` with. It presses Home, if AstroDock is still the
  default home app, which needs the "display over other apps" grant to start
  an activity from the background; and if the system put the Portal's
  screensaver back, it restores ours, but only if ours was the screensaver
  when a slideshow last appeared (`noteScreensaver`, called from
  `SlideshowController.start()`), so a screensaver chosen on purpose stays.
  See the platform note on installing over the running app.
- `presence/PortalPresence.kt` + `presence/PortalLog.kt`: what the Portal's own
  camera presence detection sees, read off the system log (`Presence.md`
  has what it logs and why it can be trusted). `PortalLog` (one per process,
  main process only, started by `StateReporter`) follows `logcat` for five
  tags (`PortalPresence.TAGS`), from an hour back so a covered lens or
  privacy mode from before the app started is known, and restarts it if it
  ends. It needs `READ_LOGS`, which only adb grants
  (`tools/setup-device.sh`, and an adb-only item in the System tab); it
  isn't started without it, since a logcat started before the grant only
  ever sees the app's own lines, and every `applySettings()` tries again.
  `PortalPresence` is pure and unit tested on lines copied from both
  Portals: "somebody" while a `Notify people presence` came in the last 75s
  (they come every 30s), "nobody" after that, and blind (`null`, with the
  reason) in privacy mode, with the lens cover closed, or in the `SLEEP`
  the power button causes, which turns the camera off. It judges a line by
  its own timestamp, so the startup backlog dates an absence when it
  happened. Lines it doesn't know change nothing, so a firmware that words
  them differently degrades to "nobody", never to a false "somebody".
  It also notices the detection getting stuck, as it once did on a Portal+
  until a reboot (`stuck`): somebody demonstrably there (a touch on the
  slideshow, through `SlideshowState.noteTouch`, or a button wake) at least
  twice, 5 minutes apart, with the camera able to see and not one report in
  between. `StateReporter` then adds a `presence` entry to `errors` and puts
  it in the alert corner beside any broker alert; the next report clears
  it. An app can't restart the detection, so it only tells.
- `ScreenAdminReceiver.kt` + `res/xml/device_admin.xml`: device admin with the
  force-lock policy only, so the app can turn the screen off. On the Portal the
  System tab's button doesn't work (see the platform notes), so
  `tools/setup-device.sh` grants it with `dpm set-active-admin`.
- `ScreenControl.kt`: what the app does to the screen, which is as little as
  possible: the Portal decides when the screensaver starts and when the screen
  goes off (see the platform notes). It turns the screen off with
  `DevicePolicyManager.lockNow()` for the night rule and MQTT `force_off`,
  holds it on with a wake lock for an install and for `force_on` (and says
  which is held, and until when, for the MQTT `state`), and holds
  the night-window arithmetic (which wraps past midnight), unit tested. It
  doesn't write `sleep_timeout` or `screen_off_timeout`; earlier versions did,
  and `tools/setup-device.sh` puts the Portal's values back.
- `SlideshowState.kt`: which picture is being shown, as one object for the whole
  process (`SlideshowState.shared`): the settings, client and picker, the
  history, the picture picked ahead, the metadata cache and whether the details
  are expanded. The home screen and the screensaver both bind to it, so the
  slideshow carries on across the switch instead of jumping to an unrelated
  picture. Picking is behind a mutex, so only one of them picks at a time.
- `SlideshowController.kt` + `res/layout/slideshow.xml`: the slideshow itself:
  the views, the timer and the gestures over `SlideshowState`. Used by both the
  home screen and the screensaver; `interactive` is false in the screensaver,
  whose touches go through `onScreensaverTouch` instead (see below).
- `SlideshowActivity.kt`: the slideshow as the home screen. It declares HOME and
  LAUNCHER, `singleTask` and `stateNotNeeded`. It only becomes the home screen
  once the user picks it.
- `SlideshowDreamService.kt` + `res/xml/dream.xml`: the same slideshow as the
  system screensaver (an Android "dream"). `isInteractive` and the other window
  properties are set in `onCreate()`, before the window is created: setting them
  in `onAttachedToWindow()` leaves the window focusable, and it then swallows
  every touch, so the screensaver can't be dismissed and the device looks
  frozen. It also ends the screensaver itself in `dispatchTouchEvent`, but only
  when the finger lifts: a screensaver that isn't interactive never lets its
  views see a touch, and ending it on the first one left the rest of the
  gesture with nowhere to go (Android doesn't move a gesture to the window
  uncovered underneath), so every action took a second tap. Until then it
  hands the touches to `SlideshowController.onScreensaverTouch`, which does
  what the home screen would have: a tap opens the app list (the player on the
  media panel, the details on the picture's line), and a swipe moves to the
  neighbour at once, without following the finger, since the screensaver is
  about to go. The home screen then shows the result through `SlideshowState`.
  At night, under the cover, a touch only wakes.
  `DreamService` doesn't pass changes to its window's attributes on to the
  window manager once the window is up (an activity does), so
  `onWindowAttributesChanged` does it; without that the night rule's backlight
  override had no effect in the screensaver.
  `isScreenBright` is false: a bright dream puts `FLAG_KEEP_SCREEN_ON` on its
  window, which the power manager counts as a screen wake lock
  (`mWakeLockSummary` gains `STAY_AWAKE`), so it never slept on its timeout
  while the screensaver ran. Measured 2026-09-25: a `SCREEN_BRIGHT_WAKE_LOCK`
  from the window manager on behalf of astrodock, held for 13h, and no "Going
  to sleep due to screen timeout" since the Portal's own screensaver last ran;
  the screen stayed on in an empty room.
  A dream has **no AppCompat theme**, so `res/layout/slideshow.xml` may only use
  framework attributes (`?android:attr/...`). An AppCompat one like
  `?attr/selectableItemBackgroundBorderless` inflates fine in the activity but
  crashes the screensaver, and a crashed screensaver leaves whatever was
  underneath on screen — which looks like the Portal launcher stealing the home
  screen back.
- `PortalState.kt`: what the Portal is doing, for the debug overlay. Tapping the
  clock shows it.
- `SystemBars.kt`: hides the status and navigation bars. The system shows them
  again whenever a window loses focus, so activities call `hideSystemBars()`
  from `onWindowFocusChanged`, not only at startup. It also lays the content out
  at full size regardless of the bars (`setDecorFitsSystemWindows(false)`, and
  the screensaver does the same), so a bar that appears for a moment doesn't
  shrink and shift the picture. `Theme.AstroDock.Fullscreen` asks for a full
  screen window up front and turns the window animation off: hiding the bars in
  code alone made the Portal's status bar flash in every time the screensaver
  handed over to the home screen.
- `AppListActivity.kt` + `res/layout/activity_app_list.xml`, `item_app.xml`,
  `item_folder.xml`, `dialog_folder.xml`: grid of apps and folders, the
  long-press menu, drag and drop, and the settings button.
- `apps/LauncherModel.kt`: the installed apps, through `LauncherApps` rather
  than `queryIntentActivities`, so other profiles are included, icons carry the
  profile badge, and the system reports installs and removals while the list is
  open. It also launches apps and opens their app info.
- `PinShortcutActivity.kt`: accepts the shortcuts other apps pin to the home
  screen, such as a page Firefox adds with "Add to Home screen" (or "Install",
  for a site that can run as an app). Android only offers that in an app while
  the default home app has an activity for `CONFIRM_PIN_SHORTCUT`. It accepts
  without asking, since the user just asked in the other app, and shows a
  toast. Android keeps the shortcuts, not us: `LauncherModel.shortcuts()`
  lists them (`FLAG_MATCH_PINNED`), `launch` starts one and `unpin` pins the
  rest of that app's. Only the default home app may do any of that, so
  anywhere else the list is empty. `LauncherModel`'s callback reports them
  changing (`onShortcutsChanged`) like it does apps.
- `apps/HomePins.kt`: the apps pinned to the home screen from the app list's
  long-press menu ("Pin to home"), by `LauncherApp.key`, in their own
  preferences file. Android keeps pinned shortcuts but has nothing like it for
  apps, so these are ours. The home screen shows both in one column
  (`HomeEntry` is what the two have in common), loading only the pinned apps'
  packages (`LauncherModel.apps(keys)`) rather than the whole list. An
  uninstalled app stays pinned, and shows again if it comes back.
- `apps/Folders.kt`: the folder rules as pure functions (`FolderOps`), so they
  can be unit tested. An app is in at most one folder, and a folder with fewer
  than two apps dissolves.
- `apps/FolderStore.kt`: saves the folders as JSON in their own
  SharedPreferences file.
- `overlay/HomeButtonService.kt` + `overlay/HomeButtonApps.kt`: a home button
  drawn on top of another app, for apps that leave no way back to the launcher.
  WhatsApp (the phone build, `com.whatsapp`) is the reason: its own header
  replaces the Portal's Back/Home bar, and the Portal has no home key. It's
  per app, chosen in the app list's long-press menu, and needs the "display over
  other apps" permission from the System tab. `AppListActivity` starts the
  service when it launches a flagged app and `SlideshowActivity.onStart` stops
  it, so the button is only there while that app is in front. The service runs
  in the foreground (with a quiet notification), because it has to outlive the
  launcher's own screen.
  Which apps get one is worked out automatically: `LauncherModel` reads each
  app's theme for `windowLightStatusBar`, because the Portal draws its Back and
  Home buttons in white and doesn't darken them, so they vanish over such an app
  (F-Droid is one). Apps that ask for it in code instead are missed, since
  their manifest theme says nothing, so `HomeButtonApps.ALWAYS` lists them by
  package name and they get a button regardless of what the theme said;
  `com.whatsapp` is there, being the app the feature was written for. The
  long-press menu can still force the button on or off per app, and that choice
  wins over both the list and the automatic detection.

The wake word listener lives in `wakeword/`, a library module that `app/`
includes, and runs in a process of its own, `:wakeword` (its screen, service
and receiver all do), so TensorFlow Lite's and ONNX Runtime's native code
can't take the home screen down, as the calls are in `:call`. It has to be part of AstroDock
rather than an app of its own: the Portal silences the microphone of any app
without an activity in front (see the platform notes), and it is AstroDock's
home screen or screensaver that is in front whenever it should listen. It
knows nothing of the rest of AstroDock but its broadcasts (`AstroDockState`,
whose names must match `StateBroadcast`'s). The phrase is "hey jarvis", a
pretrained openWakeWord model, for want of a "hey portal" one. It was "hey
rhasspy" until 2026-11-29, which misfired on TV, children and conversation:
taking out 40ms at a time showed its false alarms hanging on 160 to 200ms of
ordinary voiced speech, where a real "hey rhasspy" depended on the whole
phrase, and its model is 200 KB to the others' 0.85 to 1.3 MB. On 164s of
household audio that held its misfires, it fired 3 times (desktop run of the
same ONNX models), and hey jarvis, alexa and hey mycroft never, at most 0.23. Its sources
are in `wakeword/src/main/java/com/nicobrailo/astrodock/wakeword/`:
- `ListenerService.kt`: a foreground service that runs while the wake word is
  switched on or its screen is open, receives the broadcasts (a receiver in
  the manifest wouldn't get them), and opens the microphone only while
  `ListenGate` allows. The samples go through `WakeWordDetector` until it
  hears the phrase, which plays `Chime` (two notes made in code, unit
  tested), tells AstroDock it is listening (`ACTION_LISTENING`, with the
  recording's id, which flashes the screen and shows "I'm listening…") and
  records what follows
  (`Utterance`). With "Check the wake word with the server" on (the
  default, `WakewordSettings.verify`), it doesn't chime yet: openWakeWord's
  pretrained phrases fire on TV and conversation several times a day (hey
  rhasspy and hey jarvis alike, measured 2026-11-28 to 12-02: most false
  alarms hang on one syllable of ordinary speech, and score as high as real
  ones, up to 0.98), while Canary on bati.casa heard "jarvis" in 6 of 6 real
  triggers and 0 of 14 false ones, in about 0.2s. So the trigger, saved as
  the phrase is heard, goes to AstroDock with `ACTION_LISTENING` (verifying
  true, with the trigger and score), which sends it on with
  `on_wakeword/triggered` and darkens the screen; the recording carries on
  meanwhile, so a command said in the same breath isn't lost. On
  zmw_homeboard's yes (`ACTION_VERDICT`) it chimes, and tells AstroDock it
  is listening again (verifying false), which flashes and shows "I'm
  listening…"; `Utterance.chimeStarted` moves the chime's ignored chunks to
  then. On a no, it drops the recording and the trigger and says it
  stopped, which takes the dark down, with nothing played. The verdict may
  also be an error (`{"accept":false,"error":"stt_timeout"}`, zmw_homeboard's
  codes: `no_audio`, `save_failed`, `stt_unavailable`, `stt_timeout`,
  `stt_failed`), which it couldn't check: that drops it too, and the code
  goes with the stop (`EXTRA_ERROR`), for the overlay to say "Voice
  commands are unavailable (stt_timeout)" for 4s. No verdict in 4s
  (`VERDICT_MILLIS`: about 0.3s is usual, but zmw_homeboard gives speech to
  text 3s before it says `stt_timeout`, which should arrive to be shown) is
  the error `no_answer`. A recording
  that ends before the verdict waits for it. The Wake Word screen says what
  the server made of the last one (`ListenerStatus.verdict`). Off, it chimes
  at once, as before: for when zmw_homeboard doesn't answer, since every
  wake word would be dropped otherwise. The recording is saved as `last_recording.wav` for the
  Wake Word screen to play, and, unless nothing was said, as
  `utterances/<id>.wav`, both in `filesDir`, the second handed to the main
  process with `ACTION_UTTERANCE` (see `voice/` above) to send on and delete,
  along with `utterances/<id>.trigger.wav`, the 2s before the phrase was
  heard (`RecentAudio`, unit tested: every read fed to the detector, up to
  the end of the one it fired in, so the two files are one stretch of sound),
  and the score.
  Scores of 0.1 and over are logged, which is what tuning the threshold goes
  by, and the level every 3s. A microphone that fails to open (another app
  has it) is tried again after 10s. `START_STICKY`, and `StartReceiver`
  starts it again after a boot or an update.
- `WakeWordDetector.kt` (unit tested with fake models): openWakeWord's
  pipeline (v0.5.1, `utils.py`), which is what its models were trained on:
  every 80ms chunk gives a mel spectrogram (scaled as openWakeWord scales
  it), an embedding of the last 76 frames, and the phrase model's score on
  the last 16 embeddings; 0.5 (the threshold setting) counts as heard, once
  per phrase (`WakeWordTrigger`). The embedding is most of the cost (about
  17ms of every 80 on a Portal+, some 21% of a core in all), so while
  nobody speaks no model runs; the chunks are kept, and the first with
  speech has the last 26 processed before it, so the scores are the same as
  if nothing had been skipped. Speech is what Silero says (`SpeechStream`),
  run only on chunks loud for the room (`Quiet`: 10 dB over a noise floor
  that follows the level down at once and up slowly) and on every chunk
  while the models run, and started afresh when sound comes back after
  quiet; without Silero, loud is speech, which typing is too. Measured
  2026-11-29: about 8% of a core in a quiet room, about 35% while people
  talk. `WakeWordModels.kt` runs the three models with TensorFlow Lite (one
  thread each, direct buffers, since its array marshalling cost more than
  the models).
- `SpeechStream.kt` (unit tested with fake models) + `SileroVad.kt`: whether
  a chunk is speech, from Silero VAD (v6.2.3, MIT) run with ONNX Runtime,
  which it only comes as: 32ms frames with the 4ms before them, its
  recurrent state carried from one to the next, a chunk speech if any of its
  frames is, at Silero's thresholds (0.5 to start, down to 0.35 to carry
  on). It tells a voice from typing or clatter, which the level can't
  (measured on a Portal+ recording: a command at 0.99, a -27 dBFS noise as
  loud as it after it at most 0.32), but not one voice from another. A frame
  takes about 5ms on a Portal+; full graph optimization, tensors made once
  over direct buffers and XNNPACK made no difference. If it can't be loaded,
  the listener goes by the level alone.
- `Utterance.kt` (unit tested): what is said after the wake word, endpointed
  by level: a chunk is speech 10 dB over the detector's noise floor and, once
  somebody has spoken, no more than 20 dB under the loudest chunk so far,
  since the room around a near speaker (typing, a TV, children) is well over
  the floor but well under the voice; the floor alone ran every recording to
  8s (measured 2026-11-29: a command at -22 to -35 dBFS, then -45 to -70 with
  spikes; now it ends at 2.1s), and that Silero says is speech, which keeps
  out noise as loud as the voice (the level keeps out the voices around the
  speaker). The stream is the detector's, fed on from it. It ends once 8 of
  the last 10 chunks (0.8s)
  weren't speech, so a spike in a pause doesn't start it again, after 3s if
  nothing is said, and at 8s regardless; the first 0.7s, the chime, is
  neither speech nor silence. 16 kHz mono 16 bit WAV.
- `MicReader.kt`: reads the microphone on a thread and measures the level
  (`dbfs`, unit tested), which is what tells a microphone giving silence from
  a phrase not recognised. Its source is a setting (voice recognition by
  default, which works on the Portal+).
- `ListenGate.kt` (pure, unit tested): it listens only while the camera sees
  somebody (`occupancy.occupied` true, which is the screen's guess on a device
  whose log AstroDock can't read), AstroDock's pictures are on screen
  (`slideshow.active`), no call is up and the night rule doesn't apply. The
  pictures being on screen is what keeps it out of other apps' way: up to
  Android 9 only one app can record at a time, the next one to try simply
  fails, and WhatsApp, BatiDoorLink and AstroDock's own calls all come to the
  front before they record. A camera that can't see doesn't count as
  somebody, so the lens cover (which leaves the microphone on) closes it too.
  While its own screen is open it listens whatever AstroDock says.
- `WakewordActivity.kt` + `res/xml/wakeword_preferences.xml`: the Wake Word
  app in the app list (`LauncherModel.OWN_APPS`), with its own icon and task,
  like the alarms and the calls: the switch for listening in the background
  (off by default; turning it on asks for the microphone), the threshold,
  and, live, what it is doing and why (`ListenerStatus`, which only exists in
  `:wakeword`), the level, the score, when it last heard the phrase, and the
  last recording, which a tap plays, plus the audio source and a button that
  plays the chime. The settings are in their own file, `wakeword.xml`
  (`WakewordSettings`), read only by `:wakeword`, since SharedPreferences are
  cached per process; a file written from outside, over `run-as`, needs the
  app stopped first, or the process's cached copy is saved back over it. The
  one exception is the main process reading the switch for its availability
  record (`enabledOnDisk`, which rereads the file) until `:wakeword` tells
  it (`ACTION_WAKEWORD_SETTINGS`, sent with the value, since the file may not
  be written yet). Its resources share the app's namespace once merged, so
  they are named `wakeword_*` or `ic_wakeword*`: an `xml/preferences.xml` of
  its own was replaced by the Slideshow tab's.
- `ConfigReceiver.kt`: the wake word settings the MQTT broker sets
  (`MANAGED.md`), sent by AstroDock's main process and written here, since
  this process caches `wakeword.xml` and would save its copy back over a
  write from outside. It also stores which keys are managed, which the Wake
  Word screen hides.
- `build.gradle.kts` downloads the three models from openWakeWord's v0.5.1
  release and Silero's from its v6.2.3 tag once into Gradle's cache, checks
  their sha256, and puts them in the assets. The phrase model
  (`hey_jarvis_v0.1.tflite`) is CC BY-NC-SA 4.0. ONNX Runtime is 36 MB of
  native code, so `app/build.gradle.kts` compresses the native libraries in
  the APK (`useLegacyPackaging`), which Android unpacks as it installs: 46
  MB in all, against 75 had they been left as they are.
- The microphone is AstroDock's `RECORD_AUDIO`, which the calls use too, so
  `tools/push-config.sh --calls-enabled false` leaves it granted while the
  wake word is on.

Unit tests are in `app/src/test/` and `wakeword/src/test/`. `android.util.Log` is a no-op there
(`unitTests.isReturnDefaultValues`), and `org.json` is a stub, so code that
parses JSON can't be unit tested on the JVM.

## Behaviour

**Picking pictures** (`RandomAlbumPicker`). This is a port of the C library
[libimmich-random](../libimmich-random) (`random.c` and `browse.c`; `immich.h`
documents the API). Keep the two behaving the same.
- It fetches the album list once and caches it. `refresh()` marks the list
  stale, and it's re-fetched when the next album is picked. If that re-fetch
  fails, the old list is kept.
- Albums are visited in a random order, each once per round, and a new round
  never starts with the album that was just shown. Albums with `assetCount == 0`
  are skipped, as are the ones the `AlbumFilter` leaves out (not in
  libimmich-random, which shows every album).
- From each album it takes a random sample of its images, in album order
  (oldest first), using selection sampling (Knuth's Algorithm S). The sample
  size is `percent`% of the album (rounded, at least 1; 0 means 100%), then
  capped at `maxPictures` (0 means no cap).
- When the sample runs out, it moves on to the next album. `skipAlbum()`
  moves on before that (not in libimmich-random), for the screen coming back
  on.

**Slideshow** (`SlideshowActivity`).
- It shows the `PREVIEW` size (~1440px) and loads it with Coil, sending the
  `x-api-key` header. Coil caches pictures in memory and on disk.
- Three `ImageView`s hold the picture on screen (`cur`) and its neighbours
  (`prev`, `next`), placed one screen width to either side. As the user moves
  through pictures, the views swap roles instead of reloading.
- The picker's next picture is fetched and loaded ahead of time (`upcoming`), so
  moving forward never waits for the network.
- While swiping, the pictures follow the finger. Letting go past 25% of the
  width, or after a fling, slides to the neighbour; otherwise the picture slides
  back. Dragging towards a neighbour that isn't loaded is resisted and always
  slides back.
- Swipe left (finger moves right to left, like a photo gallery): forward. Swipe
  right: back. Moving forward always works once the next picture has loaded:
  when the newest picture is on screen, the next one is `upcoming`.
- `PictureHistory` keeps the last 20 pictures (`SlideshowState.HISTORY_SIZE`).
  Going back stops at the oldest kept one. Going forward first walks the kept
  pictures again.
- While the screen is off, the slideshow stands still: the timer, the weather
  and the media panel's poll stop on `SCREEN_OFF` and start again on
  `SCREEN_ON` (`SlideshowController.onScreen`). The screensaver can run with
  the screen off (the system starts it so after a lock), and used to keep
  fetching pictures then. The night watch carries on, being what decides the
  screen is dark as it wakes. Once the screen comes back on, the slideshow
  starts a new album (`SlideshowState.startNewAlbum`: the picker skips the
  rest of the old one, and the history after the picture on screen is
  dropped) and slides to its first picture as soon as that has loaded. At
  night that waits for the cover to go. It counts as the screen having been
  off when either slideshow saw it off or was stopped with it off, since the
  home screen is stopped as the screen goes off, perhaps before the
  broadcast.
- The home screen and the screensaver share all of that, so switching between
  them keeps the picture, the history and the expanded details. Only one of them
  is on screen at a time, so only one runs the timer.
- The timer slides to the next picture every `slideSeconds` (default 30) while
  the activity is visible. If the next picture isn't ready because picking or
  loading it failed, the tick retries instead. Every swipe restarts the timer,
  which then moves forward from wherever the user is, including from inside
  the history.
- The top left corner shows the pinned shortcuts and the apps pinned from the
  app list (`HomePins`), sorted together by name, as a column of icons (no
  labels, to keep it small over the pictures), and tapping one opens it, in
  the screensaver too (`onScreensaverTap` finds the icon by its tag). The debug
  text goes beside them. At night they are under the cover like the rest. The
  Slideshow tab can turn the column off (`showShortcuts`, on by default), which
  covers both the home screen and the screensaver; the app list always shows
  them.
- Tapping the screen opens `AppListActivity`. There's deliberately no
  long-press action: long-press fires when a swipe starts slowly.
- The bottom left corner shows a clock (`TextClock`, always `HH:mm`) and a
  line of metadata for the picture on screen: "year - place", e.g. "2024 -
  Amsterdam". The place is the city, or the state or country if the city isn't
  known. Tapping the line expands it to labelled details (album, date, place,
  coordinates, camera, lens, exposure, people, description, file name), and
  tapping again collapses it. The choice stays when the picture changes. Each
  slot fetches its picture's metadata alongside the image, so the text is ready
  when the picture slides in; if the metadata can't be fetched, the line is
  hidden.
- Above the clock, when the Slideshow tab turns it on and a place is set, is
  the current temperature and an icon for the sky. It is fetched when the
  slideshow appears and then on every hour, and the place is resolved on each
  round too, which costs nothing once it's cached but means a geocoder that was
  down at the start is tried again. Nothing on screen depends on it, so a fetch
  that fails only goes to the log and leaves the panel as it was, or hidden: the
  pictures are the point. A place the geocoder doesn't know hides the panel,
  and the settings screen says so under the field. The screensaver shows it
  too.
- The bottom right corner shows what another app is playing (title, artist and
  album, artwork when the app provides one) with previous, play/pause and next.
  Tapping the panel anywhere else opens the app that's playing (its session's
  own activity when it has one, else its launcher entry) rather than the app
  list, with the home button over it if the user or `HomeButtonApps.ALWAYS`
  asked for one; the automatic detection isn't applied there.
  The screensaver shows the text but no buttons, since a touch ends it; a
  tap on its panel opens the player like on the home screen.
  `tools/setup-device.sh` grants the notification access this needs; by hand it
  is
  `adb shell cmd notification allow_listener com.nicobrailo.astrodock/com.nicobrailo.astrodock.media.MediaListenerService`
  (`disallow_listener` to revoke). The System tab's button is no use on the
  Portal, which is why the script does it.
- Errors are shown in a text overlay over the picture.
- Whatever is wrong with the MQTT broker is shown in the top right corner (see
  `StateReporter`), and so is the Portal's presence detection looking stuck
  (`PortalPresence.stuck`). Only the home screen shows it: the screensaver is what runs
  all night, with nobody looking, so it isn't the place to complain.
- When the activity starts again, it reloads the settings. If they changed, it
  rebuilds the client and picker and clears the history. If not, it calls
  `picker.refresh()`.
- Everything in the activity runs on the main thread.

**App list** (`AppListActivity`).
- It shows every activity with `ACTION_MAIN` + `CATEGORY_LAUNCHER`, except this
  app's own (but for the Alarms and Portalcom apps, `LauncherModel.OWN_APPS`), and the pinned shortcuts, sorted by label. The `<queries>` element in
  the manifest makes those activities visible on Android 11+. Shortcuts go in
  folders like apps (by `PinnedShortcut.key`), and their long-press menu
  removes them (unpins) or, inside a folder, takes them out of it. A folder
  only drops a shortcut it can't find while AstroDock can read shortcuts at
  all: when it isn't the default home app the list is empty, which says
  nothing about what was removed.
- The list reloads in `onStart()`, so installed and removed apps show up.
- Tapping an app launches it in a new task and closes the list, so Back from
  the app returns to the slideshow.
- The gear button (top right) opens `SettingsActivity`, which is the only way to
  reach the settings on the device.
- Long-pressing an item starts a drag. Dropping an app on another app makes a
  folder; dropping it on a folder adds it. A long-press that never moves shows a
  menu instead: app info, pin to (or unpin from) the home screen, and
  uninstall for an app (hidden for system apps and other profiles), rename and ungroup for a folder. Inside an open folder, the
  menu can also take an app out. Uninstalling needs `REQUEST_DELETE_PACKAGES`
  in the manifest: without it `ACTION_DELETE` still starts the system's
  uninstaller, which closes again in the same instant, so the menu item looks
  like it does nothing and only logcat says why.
- Entries are sorted by name; there's no manual ordering.
- The long-press menu also offers a home button over that app (see
  `HomeButtonService`), which is off for every app except the ones the launcher
  detects and the ones `HomeButtonApps.ALWAYS` names.

**Calls** between Portals: see `CALLING.md` (the MQTT protocol, how the two
devices connect, waking up for a call, failures and what the screen says).

**Settings**: server URL, API key (needs `album.read`, `asset.read` and
`asset.view`), max pictures per album (default 20), percent of each album
(default 0 = all), seconds per picture (default 30) and whether to show the
pinned shortcuts over the pictures (default on). Under "Album filter", the
`AlbumFilter`: the album names to show and the ones to leave out (comma
separated, `*` and `?` are wildcards, matching the whole name, case
insensitive), and a year range (0 at either end means no limit; an album the
server gives no dates for is left out as soon as a year is set). All four are
empty by default, which shows every album. Changing any of them restarts the
slideshow, since whatever is on screen may come from an album that is now
filtered out. Under "Weather": whether to show it at all and the
place to show it for: a town or city, with a comma and the region or country
if several share the name, or "latitude, longitude". Empty hides the panel.
Changing any of it leaves the pictures alone. Any of these can instead be set
by the MQTT broker (`MANAGED.md`), which hides them here. Under "Screen": an opt-in "turn
the screen off at night" with its hours, a slider with two knobs (default
00:00 to 06:00, off), and "Show night-time mode diagnostics" (default on),
which shows or hides both night lines over the slideshow and the button (see
"Night screen off" below). Without the device admin ("Turn the screen off" in the
System tab) the night rule can't do anything, so its switch and
hours are greyed out and the reason is shown in red; this is checked every
time the tab is resumed, so granting it enables them. The red doesn't show on
a Portal set up by `tools/setup-device.sh`, whose high contrast text draws
every string black or white. The Portalcom app (in the app list, see `call/`):
whether this device takes part in calls (default off), whether it answers
by itself (default on) and after ringing how long (0 to 10s, default 3s; the
call can be declined or answered at once meanwhile), else it rings until
someone answers, for up to 45s, and who can call it, as comma separated topic prefixes (empty means
any device on the broker, so the broker's own access control is what really
decides). Calls are refused while the night rule applies, and while the Portal is in
privacy mode or its lens is covered.

**Alarms** (the Alarms app, in the app list): see `alarm/` above. Each alarm has a time, days
(none: once), the app to start (the list is every app with a media button
receiver or a play-from-search activity, plus "none, only the alarm sound"),
what to play (whatever it played last, or a playlist it was seen playing), shuffle (default on) and
a volume (default 30%), which the editor says the music rises to over the
first minute, and when it turns itself off (0 to 120 minutes in steps of 5,
default 30, 0 never). "Test" in the editor saves it, as Save does, and rings it at once; closing
the editor stops the alarm sound, since no slideshow is there to touch.

**Night screen off** (`SlideshowController.checkNight`). The night rule applies
while the hour is inside the night window, nothing has touched the slideshow
in the last 5 minutes and no alarm has rung in the last 30. It has two halves, because the Portal's presence
detection wakes the screen about every 30s while its camera sees someone, and
nothing an app can reach stops that:
- **Dark**: the slideshow is covered in black (`night_cover`) with the window's
  backlight override at 1/255, the panel's lowest (dim, not off), and the timer
  stops moving pictures. MQTT reports the slideshow as not `active`. This is
  decided the moment a slideshow appears, before it reports anything, so a
  screen the Portal has just woken never shows a picture and never reports a
  moment of `true`. Over the cover, where the home screen's alert goes, a
  line says the night rule applies and counts down to the check that will
  switch the screen off (taking the camera as it is now), or says it stays
  on while the camera sees somebody, and below that what last woke the
  screen or kept it on, and when: the newest of `PortalLog`'s last wake,
  the last touch and the camera's last report of somebody, which keeps the
  screen on every 30s without waking it (unknown without the log); it
  shows in the screensaver too, so a
  device that stays on at night shows which half isn't working. A touch on
  the cover brings the pictures back; in the screensaver a touch wakes to the home
  screen, which then isn't dark because of that touch. While a touch or an
  alarm holds the rule off at night, a line at the top centre of the
  pictures says which and counts down to the end of its grace
  (`SlideshowState.nightPause`, unit tested; the longer grace is the one
  named), so a lit screen at night doesn't look like the rule failing. It is
  only shown when the rule would otherwise apply, so not by day or without
  the device admin. Next to it, "Start night mode now" ends both graces
  (`SlideshowState.endNightGrace`, which sets a cutoff instead of forgetting
  the touch, since the wake cause and the alarm warm-up still read it, and
  stops the alarm sound as any touch would), so the cover goes up at once
  and the next check may switch the screen off. In the screensaver, tapping
  it ends the graces and wakes to the home screen, which then starts dark:
  the way to get from a screensaver that was touched to night mode. The
  Slideshow tab's "Show night-time mode diagnostics" hides both lines and
  the button, leaving a plain black cover. While either line is up, the cover follows the rule
  within the second rather than at the next check, so an alarm uncovers the
  pictures as it rings and the cover returns as the countdown reaches zero;
  switching the screen off is still left to the checks.
- **Off**: `lockNow()`, from the check that runs every 30s (the first 20s after
  the slideshow appears), when `ScreenControl.nightLockNow` (unit tested)
  says it will stick. While `PortalLog` reads the camera's reports: not while
  they say somebody is in view (the Portal would only wake it again, so it
  stays black and dim), at the first check after they stop (75s without
  one), which leaves the Portal in `STANDBY` to wake into the cover when
  somebody comes back; at once when the screen came on with nobody seen;
  and at once while the camera can't see (privacy mode, the lens cover),
  since nothing will wake it then. A button press holds it off for 5
  minutes, like a touch. Without the log (no `READ_LOGS`, or too early to
  say) it falls back to locking at most every 10 minutes
  (`NIGHT_RELOCK_MILLIS`, timed from `SlideshowState.lastNightLockAt`, which
  survives the handover to a new screensaver), by when whoever woke it may
  have gone. The check skips the lock while the screen is already
  off (`PowerManager.isInteractive`): after a lock the system starts the
  screensaver with the screen off, and its checks carry on there, which
  logged a pointless lock every 30s all night (measured 2026-10-27). Locking again on every wake, as the first version did, made the
  pictures blink on and off all night.
Both need the device admin: without it the rule does nothing, matching the
greyed out setting. Changing these settings doesn't disturb the pictures: only
the server and sampling settings reset the slideshow.

## Portal platform notes (measured on the device, 2026-09-17)

`Presence.md` has the Portal's presence detection in full, as measured on
2026-10-03 on a Portal+ and a Portal Go: the log lines that report it, the
Portal's states (`AMBIENT`, `STANDBY`, `SLEEP`), the screen's whole on/off
cycle, the lens cover and privacy mode, and the detector getting stuck. It
supersedes the notes below where they disagree. `TODO.md` is the plan for
using it.

- Production `user` build, no root. adb runs as `shell`. The Portal launcher
  (`com.facebook.alohaapps.launcher`) holds the HOME role.
- **Presence detection** runs in the Portal's camera process
  (`aloha.CameraServiceController: Notify people presence`, about every 30s
  while it sees someone). `PresenceManager` (package
  `com.facebook.alohaservices.presence`) then reports user activity to the power
  manager without changing the lights, which keeps the device awake. When the
  screen is off, it wakes it (`Full_Wakeup_PresenceManager`). The camera keeps
  watching while the screen is off.
- A third-party app **can't** ask for presence directly. The broadcasts
  (`RECEIVE_PRESENCE_TRANSITION`), the state content providers
  (`ACCESS_STATESDB`) and `IDLE_SCREEN_*` are all `signature` or `privileged`.
  It can read the log lines that report it, with `READ_LOGS` (`Presence.md`).
- What an app **can** see without that: the effects. `SCREEN_ON`/`SCREEN_OFF` and
  `DREAMING_STARTED`/`DREAMING_STOPPED` broadcasts (register them in code, not
  in the manifest), and the light sensor.
- **Timers:** `screen_off_timeout` (system setting) decides when the screensaver
  starts; the secure `sleep_timeout` decides when the screen goes off, counted
  from the last presence report. The Portal's own values are 300000 and
  1200000, and the app leaves both alone. It used to write them (a "turn the
  screen off after" slider), and gave up: the Portal kept putting its own
  back, and the measurements below were all made while fighting it. Apart
  from the night rule and MQTT's `force_on`/`force_off`, the app doesn't touch
  the screen: no wake lock, and no keep-screen-on flag, not even on the
  screensaver's window (see `SlideshowDreamService`).
- **`Notify people presence` in the log does mean somebody was seen**
  (`Presence.md`). An earlier note here said it didn't: the line kept coming
  facing a wall while `mLastUserActivityTimeNoChangeLights` didn't move. But
  presence only moves that field while the screensaver runs, never while the
  screen is awake, which is the likely explanation; with tape over the camera
  the line stops, on the Go and the Portal+ alike.
- **The screen going off with somebody in the room** therefore means the camera
  isn't seeing them, not that presence is being ignored. The Portal's own delay
  is 20 minutes, long enough to ride that out; anything much shorter blinks.
- **Screensavers stay enabled** (`tools/setup-device.sh`). Turning them off was
  tried: `screen_off_timeout` then switches the screen off directly, which looked
  worse, though that test ran while the camera was seeing nobody, so it proved
  less than it seemed. Ambient mode is also where the Portal's own slideshow
  lives, so ours belongs there too.
- **From ambient mode it took two rounds of the timeout to switch the screen
  off:** the first round ended the screensaver and woke the device, which reset
  the delay, and the second slept. Measured once, with nobody in view: last
  detection 10:56:22, wake 10:58:22, asleep 11:00:23, for a 2 minute setting.
  From an awake screen one round was enough. This was measured with the
  screensaver's keep-screen-on flag still set, so it is worth re-measuring.
- **The screensaver timeout must be longer than the screen-off delay.** While
  the screensaver runs, the system ends it once `screen_off_timeout` passes
  without activity; if `sleep_timeout` hasn't elapsed yet it *wakes the device*
  instead of sleeping, and waking resets the delay. With 60s against a 2 minute
  delay the Portal alternated screensaver/awake every 60s all night with nobody
  in the room. The Portal's own values (5 minutes against 20) are the wrong
  way round by this rule, which is worth watching now the app leaves them
  alone. Measured with the screensaver delay a minute longer: `Going to sleep due to
  timeout` exactly 2 minutes after the last activity, then
  `Waking up from Dozing ... PresenceManager` when someone came back.
- **`sleep_timeout` needs re-applying.** Writing it needs `WRITE_SECURE_SETTINGS`
  (`tools/setup-device.sh` grants it with `pm grant`), and the Portal puts its
  own 1200000 back: our first write was reverted within the same second, and the
  re-apply 20s later stuck. That fight is why the app no longer writes it.
- **Portal's ambient mode** is a screensaver:
  `screensaver_components=com.facebook.alohaapps.launcher/com.facebook.aloha.app.home.touch.HomeDreamService`,
  a windowless dream that starts the home activity. Ours replaces it, and
  ambient mode is where presence keeps the screen on, so it is what runs most of
  the time on the Portal.
- **Dark room clock:** the Portal launcher switches to a full-screen clock when
  the light sensor reads dark (`AmbientLightSensor: luxDark`). Covering the
  camera also covers the light sensor.
- A keep-screen-on flag in our app blocks sleep entirely, and with it the
  "screen off when nobody is around" behaviour. `DreamService` sets one unless
  `isScreenBright` is false, which is how the screensaver kept the screen on
  all day until 2026-09-25.
- `tools/capture-presence.sh OUT_DIR` records logcat, power, dream, top
  activity and light-sensor changes, for experiments like these.
- The Portal verifies every install made on the device against a fixed set of
  Facebook signing certificates (`com.facebook.appverifier`, logging
  "App certificate rejected"), so F-Droid and anything else fails with
  "App not installed". It's off after `tools/setup-device.sh`
  (`package_verifier_enable`, a global setting, so adb only). Installs over adb
  are never verified (`verifier_verify_adb_installs=0`), which is why this app
  installs fine.
- **The system's install dialog draws its text in the colour of whatever is
  behind it**, so it looks like a blank white page and the install can only be
  confirmed by tapping where the buttons would be. The culprit is the Portal's
  theme for the framework, the RRO `com.facebook.aloha.rro.niu.android`
  (`/vendor/overlay/NiuDeviceDefaultTheme/NiuDeviceDefaultOverlay.apk`), which
  `com.android.packageinstaller` inherits like every other app. The dialog is
  fine underneath: `uiautomator dump` reads every string and the buttons take
  taps. Measured by counting colours in the button strip: exactly one (pure
  white, so no glyphs) with the RRO on, the stock light dialog with it off.
  Night mode makes no difference, and the uninstall dialog in the same package
  is fine, being an AlertDialog theme. This hits the app's own Apps tab and its
  self-update too, since `ApkInstaller` starts the same activity.
  **Don't disable the RRO**, although `cmd overlay disable` can (its
  `mIsStatic` is false): the keyboard (LatinIME, the only IME) is themed by it
  too, and without it the keyboard's window still covers the screen (from the
  status bar down, above the app) but draws nothing, so it swallows every tap.
  Measured 2026-09-23: any text setting's dialog showed no keyboard, and its OK
  and Cancel did nothing. An earlier `tools/setup-device.sh` disabled it; the
  script now enables it, which repairs that. What fixes the installer instead
  is `high_text_contrast_enabled`, which outlines every string, so nothing can
  go invisible: measured with the RRO on, the dialog's text and its Cancel and
  Install buttons are all readable. It is a secure setting, so the app can set
  it too, and the System tab has a switch for it (`TextContrast`).
- **The system's notification access screen closes itself**, so nothing on the
  device can turn the media panel on. `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`
  (whose value really does repeat the `ACTION_` prefix, unlike its `_DETAIL_`
  sibling, so it looks like a mistake and isn't) resolves to
  `com.android.settings/.Settings$NotificationAccessSettingsActivity` and starts
  it: the log shows it created, its fragment switched in and resumed, and then
  gone about 40ms later, with no exception and no permission denial. Measured
  with astrodock force-stopped and the Portal's own settings in front too, so
  it isn't ours, and `ACTION_NOTIFICATION_SETTINGS` goes the same way; the
  screensaver and overlay screens in the same app stay up fine, and
  `android.settings.SETTINGS` opens the Portal's own settings app
  (`com.facebook.alohaapps.settings`), which has no screen for this. So
  `tools/setup-device.sh` grants it over adb, like the secure settings.
- **The system's device admin dialog refuses the app**: it says "Device
  management policies are not supported" and activates nothing, although the
  device has `android.software.device_admin` and
  `adb shell dpm set-active-admin com.nicobrailo.astrodock/.ScreenAdminReceiver`
  works (measured 2026-09-21). So `tools/setup-device.sh` grants it over adb,
  like notification access. `tools/force-uninstall.sh` exists because an
  active admin blocks `adb uninstall`, and reinstalling that way drops the
  grant, so run the setup script again afterwards.
- **Presence wakes a screen that `lockNow()` switched off.** Measured
  2026-09-21 with someone in view: every lock was followed 8-14s later by
  `Waking up from Dozing ... Full_Wakeup_PresenceManager`, on the camera's 30s
  beat, and the screensaver started again. A window's `screenBrightness` of
  1/255 gives `mActualBacklight=1` (`dumpsys display`), which is as dark as the
  screen goes while it is on. After a lock the system also starts the
  screensaver while the screen is still off, so the one the Portal wakes up to
  is already running. An app's `ACQUIRE_CAUSES_WAKEUP` wake lock wakes into
  it too ("Waking up from screen off, start dreaming"), and only a second one
  ends it, which `CallRouter` does for an incoming call (measured 2026-09-30).
- **Spotify (9.1) only does part of what its media session advertises.**
  Measured on a Portal+, 2026-10-03, with `MediaStarter`. Its actions
  include play-from-URI, play-from-search and shuffle, but from AstroDock it
  ignores both play-from requests without a trace, even with its player
  ready; play, pause, skip and shuffle work. Its `MEDIA_PLAY_FROM_SEARCH`
  activity only shows the results. A `VIEW` of
  `spotify:playlist:<id>:play` opens the playlist and plays it, from a dead
  process too, but only once Spotify is resumed: started under a screensaver
  it stays paused. With no session, a Play key to its own
  `MediaButtonReceiver` (or the system's Play key) brings it back playing
  what it played last, in about 2s. Shuffle set while it loads a playlist is
  undone when the playlist starts, and on this version the shuffle button
  only toggles (its session's "Toggle shuffle" custom action icon tells the
  two states apart); `SHUFFLE_MODE_ALL` is the same plain shuffle the button
  sets. Its session's metadata names the playlist being played
  (`com.spotify.music.extra.CONTEXT_URI`, `CONTEXT_TITLE`, also
  `CONTEXT_SHARE_URL`), and its `SpotifyMediaBrowserService`, which could
  list the library and the daily mixes, refuses AstroDock's connection.
  Following another device over Connect, its session is remote
  (`volumeType=2`, Connect's own 0 to 100 volume); with that device paused for
  a minute or two, Play through the session moved playback to the Portal: the
  session turned local and Spotify started an `AudioTrack` here at once.
  Measured 2026-10-04. Untested: a device paused for longer, or one that
  isn't paused but has gone away.
- **The Portal's own "Hey Portal" wake word is gone**, on the Portal+ at
  least (measured 2026-11-22, firmware of that date): saying it logs nothing
  at all. Meta's services still refer to `com.facebook.alohaservices.hotword`,
  which isn't on the device in any form, Alexa (still the
  `voice_interaction_service`) isn't installed, and of Qualcomm's sound
  trigger HAL only the generic HIDL wrapper is left. Loading a model of our
  own into the DSP would need `MANAGE_SOUND_TRIGGER`, which adb can't grant.
  Nothing else holds the microphone, which is why the wake word listener
  (`wakeword/`) recognises on the CPU. Not checked on the Portal Go.
- **The Portal silences the microphone for any app without an activity in
  front**, foreground service or not. Its `AudioPolicyService` has a
  `ProcessPolicy` that logs `onUidForeground() silencing for <uid> -> 0` as
  an app's last activity leaves the front, and the recording carries on
  delivering zeros (-96 dBFS) rather than failing. Measured 2026-11-22 on the
  Portal+ with the wake word listener as an app of its own: -30 to -40 dBFS
  with its own screen in front, -96 the moment the home screen was. It is
  per uid, and a screensaver counts as in front: in AstroDock's `:wakeword`
  process the level stayed real (-23 to -78 dBFS) on the home screen, under
  the screensaver started over it, and under the one the screen wakes into
  after being off, with no activity resumed at all, and "hey portal" was
  recognised there.
- **Neither the Portal+ nor the Portal Go has a hardware echo canceller or
  noise suppressor** for an app (WebRTC logs "HW AEC not supported"), so
  calls use WebRTC's software ones. Measured 2026-09-30.
- **On the Portal Go, WebRTC's ICE gathering completes before it knows of any
  network**, so an offer or answer sent on `COMPLETE` has no address in it
  and a call from the Go never connects. `CallMedia` gathers continually and
  waits for a candidate instead (see `CALLING.md`). Measured 2026-09-30.
- `tools/setup-device.sh` takes no arguments: it applies everything an app can't
  set for itself (home screen, screensaver, the Portal's own screen timers,
  bug pill, app verifier, high contrast text for the install dialog,
  notification access, the device admin, `READ_LOGS` for `PortalLog`, and
  the app-ops behind the System
  tab's other permissions: `SYSTEM_ALERT_WINDOW`, `REQUEST_INSTALL_PACKAGES`)
  and prints the result.
  Its header lists the commands to undo each one. Nothing else is needed.
- `sleep_timeout` does not stick: it was back at the Portal's 1200000 twice
  after the device dreamt and woke again, so something on the Portal resets it.
  The app doesn't write it any more; to control when the screen goes off, use the device admin
  (`ScreenAdminReceiver`) and `DevicePolicyManager.lockNow()`.
- **Installing over a running screensaver loses the screensaver setting.**
  `adb install -r` kills the dream, and the system then puts
  `screensaver_components` back to the Portal's `HomeDreamService`. Measured
  2026-09-25. Run `tools/setup-device.sh` again after such an install
  (`UpdateReceiver` also undoes it).
- **Installing over the running home screen can leave the Portal's launcher
  in front, or lose the default home app.** The install kills the app, the
  system restarts the home activity at once, finds the package still frozen
  ("Package ... is currently frozen!") and falls back to the Portal's
  `HomeActivity`. That starts our screensaver and stops it again about every
  1.3s (`PlatformDreamManager` start/stopDreaming), so the screen flips
  between the two until Home is pressed. Measured 2026-09-30 with
  `adb install -r`, once with the home screen in front and once with the
  screensaver running. In another run with the home screen in front, the
  failed restart counted as a crash, and HOME then resolved to the chooser:
  only the user (or `set-home-activity`) can fix that. With another app in
  front, as the system installer is during an update from the Apps tab, none
  of it happens. `UpdateReceiver` presses Home afterwards, which fixes the
  first two cases but not a lost default.
- Declaring HOME means that, until the user picks a default home app, pressing
  Home shows a chooser between astrodock and the Portal launcher.
- **A home app that crashes loses the default.** Android clears the preferred
  activities of a home app that isn't a system app every time it crashes, so
  the next Home press shows the chooser again, and whatever is tapped there
  becomes the home screen. Measured 2026-09-24: `tools/setup-device.sh` had
  set astrodock, then each crash of the screensaver (the `LauncherModel.stop`
  one) was followed by the chooser, and after the third the Portal launcher
  was picked in it. So a home screen that "didn't stick" is usually a crash:
  `adb logcat -b crash` and `grep 'preferred activity'` in the log show it.
- **The older Portal (`aloha_prod`, model `Portal_`) runs Android 9 (API
  28)**, so it has no role dialog, and the system's home screen settings
  (`ACTION_HOME_SETTINGS`, `Settings$AdvancedAppsActivity`) crash while laying
  out their list (`ClassCastException` from `FrameLayout.onMeasure`), before
  drawing anything, with no crash dialog since Settings is a system app.
  Nothing on the device can pick the home screen, so the System tab treats it
  as adb only there, and `tools/setup-device.sh`'s `set-home-activity` works.
  Measured 2026-09-24.
- Some apps leave no way back to the launcher. With `com.whatsapp` in front the
  Portal's SystemUI still reports its Back and Home buttons as visible, but
  nothing is drawn and taps in that area do nothing; Jellyfin and Spotify, also
  sideloaded, are fine. It happens with the Portal's own launcher as home too,
  so it isn't ours. The way out is the home button overlay above, or
  `adb shell input keyevent KEYCODE_HOME`.
- Swiping up from the bottom edge opens the Portal's Control Center (volume,
  brightness, power). It has no Home button.
- The floating bug-report pill is an overlay window (`BugnubPillViewService`)
  drawn by `com.facebook.aloha.system.services`, not by the bug-reporter app
  (disabling that app changes nothing). No setting controls it, so
  `tools/setup-device.sh` denies that package the overlay app-op and restarts
  it. That stops any other overlay from the same package too.
- Waking the screen (presence, or the power key) starts the **screensaver**, not
  the home activity, and a screensaver that fails leaves whatever was on screen
  before, which can be the Portal's `HomeActivity` even when we hold the HOME
  role. `adb logcat -d | grep -E 'PowerManagerService|DreamController'` shows
  the whole path.

## Conventions and constraints

- Don't add dependencies on Google Play Services or Firebase. The device doesn't
  have them.
- Cleartext HTTP is allowed app-wide (`usesCleartextTraffic`), because Immich
  servers on a home network are often plain `http://`.
- Immich IDs are UUIDs. Check them with `ImmichClient.isValidId` before putting
  them in a URL path.
- Comments explain why, not what. They are full sentences, written in the style
  of the existing code.
- Keep `AGENTS.md` in sync with any change to behaviour or structure.

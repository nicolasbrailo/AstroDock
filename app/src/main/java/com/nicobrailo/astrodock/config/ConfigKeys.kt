package com.nicobrailo.astrodock.config

import com.nicobrailo.astrodock.Settings
import com.nicobrailo.astrodock.call.CallSettings
import com.nicobrailo.astrodock.call.Calls
import com.nicobrailo.astrodock.mqtt.MqttSettings
import com.nicobrailo.astrodock.wakeword.WakewordSettings

// What a setting may be set to, and how its preference stores it
sealed interface ConfigType {
    object Bool : ConfigType
    object Text : ConfigType
    // asText for the numbers an EditTextPreference keeps as a string; the
    // sliders keep an int
    data class Number(val range: IntRange, val asText: Boolean) : ConfigType
    data class Choice(val values: Set<String>) : ConfigType
}

// Which preferences file a setting is in. WAKEWORD is only written by the
// ":wakeword" process, which caches it (see wakeword's ConfigReceiver).
enum class ConfigStore { MAIN, WAKEWORD }

// One setting the MQTT broker can set: "<section>.<name>" in the config
// document (MANAGED.md), stored as `pref`
data class ConfigKey(
    val section: String,
    val name: String,
    val pref: String,
    val type: ConfigType,
    val store: ConfigStore = ConfigStore.MAIN,
    // Never logged
    val secret: Boolean = false,
) {
    val path: String get() = "$section.$name"
}

// Every setting the broker can set. Not the MQTT connection, which a bad
// config could otherwise cut off for good, nor the alarms, which are set on
// the device. The ranges are the ones the settings' own load() accepts.
object ConfigKeys {
    private fun number(range: IntRange) = ConfigType.Number(range, asText = true)
    private fun slider(range: IntRange) = ConfigType.Number(range, asText = false)

    val ALL: List<ConfigKey> = listOf(
        ConfigKey("slideshow", "server_url", Settings.KEY_SERVER_URL, ConfigType.Text),
        ConfigKey("slideshow", "api_key", Settings.KEY_API_KEY, ConfigType.Text, secret = true),
        ConfigKey("slideshow", "max_pictures", Settings.KEY_MAX_PICTURES, number(Settings.MAX_PICTURES_RANGE)),
        ConfigKey("slideshow", "percent", Settings.KEY_PERCENT, slider(Settings.PERCENT_RANGE)),
        ConfigKey("slideshow", "slide_seconds", Settings.KEY_SLIDE_SECONDS, slider(Settings.SLIDE_SECONDS_RANGE)),
        ConfigKey("slideshow", "show_shortcuts", Settings.KEY_SHOW_SHORTCUTS, ConfigType.Bool),

        ConfigKey("albums", "include", Settings.KEY_ALBUM_INCLUDE, ConfigType.Text),
        ConfigKey("albums", "exclude", Settings.KEY_ALBUM_EXCLUDE, ConfigType.Text),
        ConfigKey("albums", "from_year", Settings.KEY_ALBUM_FROM_YEAR, number(Settings.YEAR_RANGE)),
        ConfigKey("albums", "to_year", Settings.KEY_ALBUM_TO_YEAR, number(Settings.YEAR_RANGE)),

        ConfigKey("weather", "enabled", Settings.KEY_WEATHER_ENABLED, ConfigType.Bool),
        ConfigKey("weather", "place", Settings.KEY_WEATHER_PLACE, ConfigType.Text),
        ConfigKey("weather", "relay_url", Settings.KEY_WEATHER_RELAY_URL, ConfigType.Text),
        ConfigKey("weather", "relay_fallback", Settings.KEY_WEATHER_RELAY_FALLBACK, ConfigType.Bool),

        ConfigKey("night", "enabled", Settings.KEY_NIGHT_SCREEN_OFF, ConfigType.Bool),
        ConfigKey("night", "start_hour", Settings.KEY_NIGHT_START_HOUR, number(Settings.HOUR_RANGE)),
        ConfigKey("night", "end_hour", Settings.KEY_NIGHT_END_HOUR, number(Settings.HOUR_RANGE)),
        ConfigKey("night", "diagnostics", Settings.KEY_NIGHT_DIAGNOSTICS, ConfigType.Bool),

        ConfigKey("announcements", "audio", MqttSettings.KEY_AUDIO_ANNOUNCEMENTS, ConfigType.Bool),

        ConfigKey("calls", "enabled", CallSettings.KEY_ENABLED, ConfigType.Bool),
        ConfigKey("calls", "allowed", CallSettings.KEY_ALLOWED, ConfigType.Text),
        ConfigKey("calls", "auto_answer", CallSettings.KEY_AUTO_ANSWER, ConfigType.Bool),
        ConfigKey(
            "calls", "auto_answer_seconds", CallSettings.KEY_AUTO_ANSWER_SECONDS,
            slider(0..Calls.AUTO_ANSWER_MAX_SECONDS),
        ),

        ConfigKey("wakeword", "enabled", WakewordSettings.KEY_ENABLED, ConfigType.Bool, ConfigStore.WAKEWORD),
        ConfigKey("wakeword", "verify", WakewordSettings.KEY_VERIFY, ConfigType.Bool, ConfigStore.WAKEWORD),
        ConfigKey(
            "wakeword", "threshold", WakewordSettings.KEY_THRESHOLD,
            slider(WakewordSettings.THRESHOLD_RANGE), ConfigStore.WAKEWORD,
        ),
        ConfigKey(
            "wakeword", "source", WakewordSettings.KEY_SOURCE,
            ConfigType.Choice(WakewordSettings.SOURCE_NAMES), ConfigStore.WAKEWORD,
        ),
    )

    val SECTIONS: Set<String> = ALL.map { it.section }.toSet()
}

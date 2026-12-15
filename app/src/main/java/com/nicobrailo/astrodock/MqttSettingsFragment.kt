package com.nicobrailo.astrodock

import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.nicobrailo.astrodock.config.ManagedConfig
import com.nicobrailo.astrodock.mqtt.MqttSettings
import com.nicobrailo.astrodock.mqtt.RetainedTopics
import com.nicobrailo.astrodock.mqtt.StateReporter

// Where to publish this device's state (see mqtt/StateReporter.kt). The
// slideshow picks up changes when it next comes to the foreground.
class MqttSettingsFragment : PreferenceFragmentCompat() {
    private companion object {
        const val KEY_CONFIG_STATUS = "config_status"
    }

    // The topic list depends on the prefix, which is edited on this screen
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MqttSettings.KEY_TOPIC_PREFIX) showTopics()
        // Applied at once, rather than when a slideshow next appears
        if (key == ManagedConfig.KEY_MANAGED) {
            StateReporter.get(requireContext()).applySettings()
            showConfig()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.mqtt_preferences, rootKey)

        findPreference<EditTextPreference>(MqttSettings.KEY_HOST)?.setOnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }

        findPreference<EditTextPreference>(MqttSettings.KEY_PORT)?.apply {
            setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_NUMBER }
            setOnPreferenceChangeListener { _, value ->
                val ok = (value as String).trim().toIntOrNull()?.let { it in MqttSettings.PORT_RANGE } == true
                if (!ok) {
                    val message = getString(
                        R.string.settings_invalid_number,
                        MqttSettings.PORT_RANGE.first,
                        MqttSettings.PORT_RANGE.last,
                    )
                    Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
                }
                ok
            }
        }

        findPreference<EditTextPreference>(MqttSettings.KEY_PASSWORD)?.apply {
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            setSummaryProvider { pref ->
                val set = !(pref as EditTextPreference).text.isNullOrBlank()
                getString(if (set) R.string.settings_api_key_set else R.string.settings_api_key_not_set)
            }
        }

        showTopics()
    }

    override fun onResume() {
        super.onResume()
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(prefsListener)
        // It may have been pushed over adb meanwhile
        showTopics()
        showConfig()
    }

    override fun onPause() {
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    // What came of the config from the broker (MANAGED.md). What it sets
    // isn't shown, since it can't be changed here.
    private fun showConfig() {
        val context = requireContext()
        // Hidden with its category, its only setting
        val audioManaged = MqttSettings.KEY_AUDIO_ANNOUNCEMENTS in ManagedConfig.managedPrefs(context)
        findPreference<Preference>(MqttSettings.KEY_AUDIO_ANNOUNCEMENTS)?.parent?.isVisible = !audioManaged
        val status = findPreference<Preference>(KEY_CONFIG_STATUS) ?: return
        val report = ManagedConfig.report(context)
        val problem = ManagedConfig.problem(context)
        status.summary = when {
            !ManagedConfig.isOn(context) -> getString(R.string.config_status_off)
            report.isNull("applied_at") && problem == null -> getString(R.string.config_status_waiting)
            else -> listOfNotNull(
                if (report.isNull("applied_at")) {
                    null
                } else {
                    val sections = report.optJSONArray("sections")
                    getString(
                        R.string.config_status_applied,
                        report.optString("rev"),
                        DateUtils.getRelativeTimeSpanString(report.optLong("applied_at") * 1000),
                        if (sections == null || sections.length() == 0) {
                            getString(R.string.config_status_none)
                        } else {
                            (0 until sections.length()).joinToString(", ") { sections.optString(it) }
                        },
                    )
                },
                problem?.let { getString(R.string.config_status_problem, it) },
            ).joinToString("\n")
        }
    }

    // What the broker will see, with the prefix as it will really be used
    private fun showTopics() {
        val preference = findPreference<Preference>("mqtt_topics") ?: return
        val settings = MqttSettings.load(requireContext())
        preference.summary = RetainedTopics.OURS.joinToString("\n") { settings.topicPrefix + it }
    }
}

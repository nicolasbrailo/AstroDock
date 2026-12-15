package com.nicobrailo.astrodock.config

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import androidx.preference.PreferenceManager
import com.nicobrailo.astrodock.wakeword.ConfigReceiver
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

// Settings set by the MQTT broker (MANAGED.md). zmw_astrodock_config
// publishes a document to <prefix>config, retained, and while the MQTT tab's
// "Config managed by the MQTT broker" is on, it is written into the same
// preferences the settings screens write. So whatever reads a setting carries
// on as before, and the device keeps its last config while the broker is
// down. Main process, main thread.
object ManagedConfig {
    // In the default preferences, next to the broker it applies to
    const val KEY_MANAGED = "config_managed"
    // Under our prefix; RetainedTopics never clears it, being the broker's
    const val TOPIC = "config"

    private const val TAG = "ManagedConfig"
    // What was applied, in a file of its own: it is derived, not a setting
    private const val PREFS = "managed_config"
    // The payload's hash, so the copy every reconnect brings is ignored
    private const val KEY_HASH = "hash"
    private const val KEY_SECTIONS = "sections"
    private const val KEY_REPORT = "report"
    // One preference on screen (NightHoursPreference) for two settings
    private const val NIGHT_HOURS_PREF = "night_hours"

    // The last <prefix>config heard, managed or not, so switching it on
    // applies it at once; empty for none
    private var lastPayload: ByteArray? = null

    fun isOn(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY_MANAGED, false)

    // A new connection, maybe to another prefix, which will say for itself
    fun forget() {
        lastPayload = null
    }

    // <prefix>config arrived. True if any settings changed.
    fun receive(context: Context, payload: ByteArray): Boolean {
        lastPayload = payload
        return sync(context)
    }

    // Brings the settings in line with the switch and the last config heard.
    // True if anything changed. Called on every StateReporter.applySettings(),
    // which is how the switch takes effect.
    fun sync(context: Context): Boolean {
        val prefs = prefs(context)
        val applied = prefs.contains(KEY_HASH)
        if (!isOn(context)) {
            if (!applied) return false
            release(context, "switched off")
            return true
        }
        val payload = lastPayload ?: return false
        if (payload.isEmpty()) {
            // zmw_astrodock_config clears it for a device it no longer lists
            if (!applied) return false
            release(context, "no config on the broker")
            return true
        }
        val hash = sha256(payload)
        if (hash == prefs.getString(KEY_HASH, null)) return false
        apply(context, payload, hash)
        return true
    }

    private fun apply(context: Context, payload: ByteArray, hash: String) {
        val document = try {
            toMap(JSONObject(String(payload, Charsets.UTF_8)))
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable config, keeping the settings as they are", e)
            // The hash too, so the same broken document isn't parsed again on
            // every reconnect; the sections managed before stay so
            prefs(context).edit()
                .putString(KEY_HASH, hash)
                .putString(KEY_REPORT, reportJson(null, "not a JSON object").toString())
                .commit()
            return
        }
        val check = ConfigCheck.of(document)

        val main = PreferenceManager.getDefaultSharedPreferences(context)
        val stored = main.all
        val changed = ArrayList<String>()
        val editor = main.edit()
        for ((key, value) in check.values) {
            if (key.store != ConfigStore.MAIN) continue
            val asStored = if (key.type is ConfigType.Number && key.type.asText) value.toString() else value
            if (stored[key.pref] != asStored) changed.add(key.path)
            when (asStored) {
                is Boolean -> editor.putBoolean(key.pref, asStored)
                is Int -> editor.putInt(key.pref, asStored)
                is String -> editor.putString(key.pref, asStored)
            }
        }
        editor.commit()
        tellWakeword(
            context,
            check.values.filterKeys { it.store == ConfigStore.WAKEWORD }.mapKeys { it.key.pref },
            ConfigKeys.ALL.filter { it.store == ConfigStore.WAKEWORD && it.section in check.sections }
                .map { it.pref }.toSet(),
        )

        prefs(context).edit()
            .putString(KEY_HASH, hash)
            .putStringSet(KEY_SECTIONS, check.sections)
            .putString(KEY_REPORT, reportJson(check, null).toString())
            .commit()
        // Paths only: a value may be the API key
        Log.i(
            TAG,
            "Applied config ${check.rev}: sections ${check.sections}, changed $changed, " +
                "missing ${check.missing}, unknown ${check.unknown}, invalid ${check.invalid}",
        )
    }

    // The device's own again, keeping the values the broker set
    private fun release(context: Context, why: String) {
        Log.i(TAG, "Settings are the device's again: $why")
        prefs(context).edit().clear().commit()
        tellWakeword(context, emptyMap(), emptySet())
    }

    // The wake word's settings are in a file only ":wakeword" may write
    private fun tellWakeword(context: Context, values: Map<String, Any>, managed: Set<String>) {
        val bundle = Bundle()
        for ((key, value) in values) {
            when (value) {
                is Boolean -> bundle.putBoolean(key, value)
                is Int -> bundle.putInt(key, value)
                is String -> bundle.putString(key, value)
            }
        }
        context.sendBroadcast(
            Intent(context, ConfigReceiver::class.java)
                .putExtra(ConfigReceiver.EXTRA_VALUES, bundle)
                .putExtra(ConfigReceiver.EXTRA_MANAGED_KEYS, managed.toTypedArray())
        )
    }

    // The sections the broker sets now
    fun sections(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SECTIONS, null).orEmpty()

    // The preferences (in the default file) the settings screens grey out
    fun managedPrefs(context: Context): Set<String> {
        val sections = sections(context)
        val prefs = ConfigKeys.ALL
            .filter { it.store == ConfigStore.MAIN && it.section in sections }
            .map { it.pref }
            .toMutableSet()
        if ("night" in sections) prefs.add(NIGHT_HOURS_PREF)
        return prefs
    }

    // For the state record (MANAGED.md): null where there is nothing to say
    fun report(context: Context): JSONObject {
        val stored = prefs(context).getString(KEY_REPORT, null)?.let {
            try {
                JSONObject(it)
            } catch (e: JSONException) {
                null
            }
        } ?: reportJson(null, null)
        return stored.put("managed", isOn(context))
    }

    // What is wrong with the config applied, for the state record's errors
    // and the MQTT tab, or null. Missing and unknown keys are not errors:
    // they are what a server and a device of different ages look like.
    fun problem(context: Context): String? {
        val report = report(context)
        if (!report.isNull("error")) return report.optString("error")
        val invalid = report.optJSONArray("invalid") ?: return null
        if (invalid.length() == 0) return null
        return (0 until invalid.length()).joinToString(", ") {
            val item = invalid.getJSONObject(it)
            "${item.optString("key")}: ${item.optString("reason")}"
        }
    }

    private fun reportJson(check: ConfigCheck?, error: String?): JSONObject {
        fun list(items: Collection<String>?) = items?.let { JSONArray(it) } ?: JSONArray()
        val applied = check != null
        return JSONObject()
            .put("rev", check?.rev ?: JSONObject.NULL)
            .put("applied_at", if (applied) System.currentTimeMillis() / 1000 else JSONObject.NULL)
            .put("sections", list(check?.sections))
            .put("missing", list(check?.missing))
            .put("unknown", list(check?.unknown))
            .put("invalid", JSONArray().apply {
                check?.invalid?.forEach { put(JSONObject().put("key", it.key).put("reason", it.reason)) }
            })
            .put("error", error ?: JSONObject.NULL)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sha256(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    private fun toMap(json: JSONObject): Map<String, Any?> =
        json.keys().asSequence().associateWith { toValue(json.opt(it)) }

    private fun toValue(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> toMap(value)
        is JSONArray -> (0 until value.length()).map { toValue(value.opt(it)) }
        else -> value
    }
}

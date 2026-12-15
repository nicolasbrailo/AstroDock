package com.nicobrailo.astrodock.wakeword

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log

// The wake word settings the MQTT broker sets (AstroDock's config/
// ManagedConfig.kt, MANAGED.md). AstroDock's main process can't write them
// itself: this process keeps its own cached copy of the file, and would save
// it back over whatever was written from outside the next time it saves
// anything, which it does with every wake word.
class ConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bundle = intent.getBundleExtra(EXTRA_VALUES) ?: Bundle()
        @Suppress("DEPRECATION")
        val values = bundle.keySet().mapNotNull { key -> bundle.get(key)?.let { key to it } }.toMap()
        val managed = intent.getStringArrayExtra(EXTRA_MANAGED_KEYS).orEmpty().toSet()
        Log.i(TAG, "From the broker: ${values.keys.sorted()}, managed: ${managed.sorted()}")
        WakewordSettings.applyConfig(context, values, managed)
        // Starts or stops the listener, and tells AstroDock whether it
        // listens, as the switch on its screen would
        WakewordSettings.apply(context)
    }

    companion object {
        private const val TAG = "WakewordConfig"
        // Setting key to value (Boolean, Int or String)
        const val EXTRA_VALUES = "values"
        // The settings the broker sets, set or not
        const val EXTRA_MANAGED_KEYS = "managed_keys"
    }
}

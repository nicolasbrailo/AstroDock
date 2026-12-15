# Settings managed by the MQTT broker

A device can take its settings from the broker instead of its own screens, so
a house of Portals is set up from one file: zmw_astrodock_config (in
`~/src/rembaticasa/zigbee2mqtt2web`) publishes each device's settings, and the
device writes them into the same preferences its settings screens write. Code:
`app/.../config/` (`ConfigKeys`, `ConfigCheck`, `ManagedConfig`) and wakeword's
`ConfigReceiver`.

## Turning it on

On the device, in the MQTT tab, set up the broker as usual and turn on "Config
managed by the MQTT broker" (`config_managed`), or
`tools/push-config.sh --config-managed true`. The broker connection itself is
never managed: a bad config could otherwise cut the device off for good. Nor
are the alarms, which are set on the device, nor what only adb can grant
(`tools/setup-device.sh` still has to run once).

Turning it off gives the settings back to the device, as they were last set.

## The document

The broker keeps it retained at `<prefix>config` (QoS 1), the device's own
topic prefix. It is the broker's, so the device never clears it
(`RetainedTopics`), and, unlike a command, the device acts on the retained copy:
that is how it gets its settings on every connect.

```json
{
  "rev": "3f9a1c02",
  "slideshow": {"server_url": "http://10.0.0.20:2283", "api_key": "...", "max_pictures": 20,
                "percent": 0, "slide_seconds": 30, "show_shortcuts": true},
  "albums": {"include": "", "exclude": "", "from_year": 0, "to_year": 0},
  "weather": {"enabled": true, "place": "Dublin", "relay_url": "http://10.0.0.10:4198/",
              "relay_fallback": true},
  "night": {"enabled": true, "start_hour": 0, "end_hour": 6, "diagnostics": true},
  "announcements": {"audio": true},
  "calls": {"enabled": true, "allowed": "", "auto_answer": true, "auto_answer_seconds": 3},
  "wakeword": {"enabled": false, "verify": true, "threshold": 50, "source": "voice_recognition"}
}
```

`ConfigKeys` is the list: each key's section and name, the preference it is
stored as, and what it may be (the same ranges the settings' own `load()`
accepts). `rev` is whatever the sender calls this version of the document
(zmw_astrodock_config uses a hash of it); the device only reports it back.

The rules, which are what let a server and a device of different ages work
together:
- A section the document leaves out isn't managed: the device's screens still
  set it.
- A section that is there is managed as a whole: its settings are hidden on
  the device's screens (the Slideshow tab, the MQTT tab's audio switch, the
  Portalcom and Wake Word apps), which say instead that some settings come
  from the broker.
- A key left out of a managed section keeps the value the device has, and is
  reported as `missing`.
- A key or section this version doesn't know is ignored and reported as
  `unknown`. So a key is never renamed or given a new meaning: a new one is
  added instead.
- A value of the wrong type, or out of range, is not applied (the device keeps
  its own) and is reported as `invalid`. Types are strict: `30`, not `"30"`.
- A document that isn't JSON changes nothing, and is reported as `error`.
- An empty retained message (no config for this device) gives the settings
  back to the device, keeping their values.

The device keeps the payload's hash, so the copy every reconnect brings is
ignored. A change is applied at once: the slideshow on screen reloads its
settings (`Command.SettingsChanged`), the availability record is republished
if calls or audio announcements changed, and the wake word settings go to the
`:wakeword` process, which writes them itself, since it caches its file.

Live commands that change a setting (`set_album_filter`,
`set_transition_time_secs`) still work, until the next config is applied.

## What the device reports

The `state` record's `config`:

```json
"config": {"managed": true, "rev": "3f9a1c02", "applied_at": 1765800000,
           "sections": ["slideshow", "night"], "missing": ["night.diagnostics"],
           "unknown": ["slideshow.kenburns"],
           "invalid": [{"key": "slideshow.slide_seconds", "reason": "out of range 5..300"}],
           "error": null}
```

`rev` and `applied_at` are null until a document has been applied. An
`invalid` key or an `error` also goes into `errors` (source `config`); missing
and unknown keys don't, being what a server and a device of different ages
look like. `app.version_code` says which AstroDock it is.

## Trying it without the service

```sh
mosquitto_pub -h BROKER -r -q 1 -t portaloft-portal/config -m '{"rev":"t1","night":{"enabled":false}}'
mosquitto_sub -h BROKER -t portaloft-portal/state | jq .config
mosquitto_pub -h BROKER -r -n -t portaloft-portal/config   # unmanaged again
```

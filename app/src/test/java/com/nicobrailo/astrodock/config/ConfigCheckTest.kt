package com.nicobrailo.astrodock.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigCheckTest {
    private val keys = listOf(
        ConfigKey("slideshow", "server_url", "server_url", ConfigType.Text),
        ConfigKey("slideshow", "slide_seconds", "slide_seconds", ConfigType.Number(5..300, asText = false)),
        ConfigKey("slideshow", "max_pictures", "max_pictures_per_album", ConfigType.Number(0..100, asText = true)),
        ConfigKey("night", "enabled", "night_screen_off", ConfigType.Bool),
        ConfigKey("wakeword", "source", "source", ConfigType.Choice(setOf("mic", "camcorder")), ConfigStore.WAKEWORD),
    )

    private fun values(check: ConfigCheck) = check.values.mapKeys { it.key.path }

    @Test
    fun takesEveryKeyOfTheSectionsItHas() {
        val check = ConfigCheck.of(
            mapOf(
                "rev" to "abc123",
                "slideshow" to mapOf("server_url" to "http://immich", "slide_seconds" to 60, "max_pictures" to 20),
                "night" to mapOf("enabled" to true),
            ),
            keys,
        )
        assertEquals("abc123", check.rev)
        assertEquals(
            mapOf(
                "slideshow.server_url" to "http://immich",
                "slideshow.slide_seconds" to 60,
                "slideshow.max_pictures" to 20,
                "night.enabled" to true,
            ),
            values(check),
        )
        assertEquals(setOf("slideshow", "night"), check.sections)
        assertTrue(check.missing.isEmpty())
        assertTrue(check.unknown.isEmpty())
        assertTrue(check.invalid.isEmpty())
    }

    @Test
    fun aSectionLeftOutIsNotManagedNorMissing() {
        val check = ConfigCheck.of(mapOf("night" to mapOf("enabled" to false)), keys)
        assertEquals(setOf("night"), check.sections)
        assertTrue(check.missing.isEmpty())
    }

    @Test
    fun aKeyLeftOutIsMissingAndKeepsItsValue() {
        val check = ConfigCheck.of(mapOf("slideshow" to mapOf("server_url" to "http://immich")), keys)
        assertEquals(listOf("slideshow.slide_seconds", "slideshow.max_pictures"), check.missing)
        assertEquals(mapOf("slideshow.server_url" to "http://immich"), values(check))
        assertEquals(setOf("slideshow"), check.sections)
    }

    @Test
    fun unknownKeysAndSectionsAreIgnoredAndReported() {
        val check = ConfigCheck.of(
            mapOf(
                "night" to mapOf("enabled" to true, "dim_to" to 3),
                "hologram" to mapOf("on" to true),
            ),
            keys,
        )
        assertEquals(listOf("night.dim_to", "hologram"), check.unknown)
        assertEquals(mapOf("night.enabled" to true), values(check))
        assertEquals(setOf("night"), check.sections)
    }

    @Test
    fun badValuesAreReportedAndNotApplied() {
        val check = ConfigCheck.of(
            mapOf(
                "slideshow" to mapOf("server_url" to 3, "slide_seconds" to 2, "max_pictures" to "20"),
                "night" to mapOf("enabled" to "yes"),
                "wakeword" to mapOf("source" to "telepathy"),
            ),
            keys,
        )
        assertTrue(check.values.isEmpty())
        assertEquals(
            listOf(
                "slideshow.server_url", "slideshow.slide_seconds", "slideshow.max_pictures",
                "night.enabled", "wakeword.source",
            ),
            check.invalid.map { it.key },
        )
        assertEquals("out of range 5..300", check.invalid[1].reason)
        // Still managed: the device's own value stays, but can't be changed there
        assertEquals(setOf("slideshow", "night", "wakeword"), check.sections)
    }

    @Test
    fun aSectionThatIsNotAnObjectIsInvalidAndNotManaged() {
        val check = ConfigCheck.of(mapOf("night" to true), keys)
        assertEquals(listOf(ConfigCheck.Invalid("night", "expected an object")), check.invalid)
        assertTrue(check.sections.isEmpty())
    }

    @Test
    fun numbersMayComeAsAnyWholeNumberButNotAFraction() {
        // org.json hands over Integer, Long or Double depending on the text
        val whole = ConfigCheck.of(mapOf("slideshow" to mapOf("slide_seconds" to 60.0, "max_pictures" to 7L)), keys)
        assertEquals(mapOf("slideshow.slide_seconds" to 60, "slideshow.max_pictures" to 7), values(whole))
        val fraction = ConfigCheck.of(mapOf("slideshow" to mapOf("slide_seconds" to 60.5)), keys)
        assertEquals(listOf("slideshow.slide_seconds"), fraction.invalid.map { it.key })
    }

    @Test
    fun aNullValueIsInvalid() {
        val check = ConfigCheck.of(mapOf("night" to mapOf("enabled" to null)), keys)
        assertEquals(listOf("night.enabled"), check.invalid.map { it.key })
    }

    @Test
    fun theRevMayBeANumberOrAbsent() {
        assertEquals("7", ConfigCheck.of(mapOf("rev" to 7), keys).rev)
        assertNull(ConfigCheck.of(emptyMap(), keys).rev)
    }

    @Test
    fun everyRealKeyHasItsOwnPathAndPreference() {
        val all = ConfigKeys.ALL
        assertEquals(all.size, all.map { it.path }.toSet().size)
        assertEquals(all.size, all.map { it.store to it.pref }.toSet().size)
    }
}

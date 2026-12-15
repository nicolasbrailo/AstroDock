package com.nicobrailo.astrodock.mqtt

import org.junit.Assert.assertEquals
import org.junit.Test

class RetainedTopicsTest {
    @Test
    fun clearsLeftoversButNotWhatWeRepublish() {
        val found = setOf(
            "portaloft/state",
            "portaloft/availability",
            "portaloft/state/bridge",
            "portaloft/state/occupancy",
            "portaloft/state/slideshow_active",
            "portaloft/cmd/ambience/next",
        )
        assertEquals(
            setOf(
                "portaloft/state/bridge",
                "portaloft/state/occupancy",
                "portaloft/state/slideshow_active",
                "portaloft/cmd/ambience/next",
            ),
            RetainedTopics.toClear(found, "portaloft/", keep = RetainedTopics.ours("portaloft/"))
        )
    }

    @Test
    fun neverClearsTheConfigTheBrokerKeepsForUs() {
        // zmw_astrodock_config's, not ours (MANAGED.md)
        val found = setOf("portaloft/config", "portaloft/state/bridge")
        assertEquals(setOf("portaloft/state/bridge"), RetainedTopics.toClear(found, "portaloft/"))
    }

    @Test
    fun leavesOtherDevicesUnderTheSamePrefixAlone() {
        val found = setOf("home/state/occupancy", "home/kitchen/availability", "home/doctor")
        assertEquals(setOf("home/state/occupancy"), RetainedTopics.toClear(found, "home/"))
    }

    @Test
    fun anOldPrefixLosesEverythingOfOursButNotTheNewOne() {
        // Moving from "portal/" to "portal/office/", which sits inside it
        val found = setOf("portal/state", "portal/availability", "portal/office/availability")
        assertEquals(
            setOf("portal/state", "portal/availability"),
            RetainedTopics.toClear(found, "portal/", skipPrefix = "portal/office/")
        )
    }
}

package com.phairplay

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MainActivityTest — Instrumented smoke tests for the single-Activity shell.
 *
 * WHY: Unit tests can mock Android APIs, but the real Activity inflation,
 * window layout and Fragment transaction only run on a device (or emulator).
 * These tests guard the basic startup path:
 * - Does MainActivity come up and reach RESUMED without crashing?
 * - Is the navigation panel / content area visible on start?
 * - Does the full-screen streaming overlay stay hidden while idle?
 *
 * HOW: ActivityScenarioRule starts (or brings to front) MainActivity for each
 * test. MainActivity was refactored to a nav-panel + Fragment layout
 * (HomeFragment/SettingsFragment); the old `waiting_container` no longer exists,
 * so the idle screen is now the HomeFragment inside `content_container`.
 *
 * Run on a connected device with:
 *   ./gradlew connectedFiretvDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    /**
     * Test: MainActivity reaches RESUMED without crashing.
     *
     * If the Activity or its initial Fragment transaction throws, the scenario
     * fails during setup/resume. This is the most basic startup guarantee.
     */
    @Test
    fun mainActivity_resumesWithoutCrash() {
        assertEquals(Lifecycle.State.RESUMED, activityRule.scenario.state)
    }

    /**
     * Test: The shell UI is visible on start.
     *
     * The nav panel and fragment content container make up the idle home UI;
     * if either is missing or zero-sized the user sees a blank screen.
     */
    @Test
    fun mainActivity_showsHomeShellOnStart() {
        onView(withId(R.id.nav_panel))
            .check(matches(isDisplayed()))
        onView(withId(R.id.content_container))
            .check(matches(isDisplayed()))
    }

    /**
     * Test: The streaming overlay is hidden while idle.
     *
     * streaming_container is the full-screen black overlay used during DLNA/
     * AirPlay playback. It starts GONE; if it were visible at startup it would
     * cover the home UI with a black screen.
     */
    @Test
    fun mainActivity_streamingContainerHiddenOnStart() {
        onView(withId(R.id.streaming_container))
            .check(matches(not(isDisplayed())))
    }
}

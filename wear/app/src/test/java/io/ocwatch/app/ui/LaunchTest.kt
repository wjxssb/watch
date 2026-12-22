package io.ocwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The way in: which mark is on the dial for what is known, and how long each is held. */
class LaunchTest {
    private fun facts(node: String, paired: Boolean = false, tailscale: Boolean = true) = LaunchFacts(tailscale, node, paired)

    @Test fun joiningThenLinkingThenConnected() {
        assertEquals(LaunchStage.Joining, stageOf(facts("stopped"), late = false))
        assertEquals(LaunchStage.Joining, stageOf(facts("starting"), late = false))
        assertEquals(LaunchStage.Linking, stageOf(facts("running"), late = false))
        assertEquals(LaunchStage.Connected, stageOf(facts("running", paired = true), late = false))
    }

    @Test fun aDirectWayHasNoNetworkToJoin() {
        assertEquals(LaunchStage.Linking, stageOf(facts("stopped", tailscale = false), late = false))
        assertEquals(LaunchStage.Connected, stageOf(facts("stopped", paired = true, tailscale = false), late = false))
        // The node's trouble is nothing to it.
        assertEquals(LaunchStage.Linking, stageOf(facts("error", tailscale = false), late = false))
    }

    @Test fun troubleIsSaidOnlyWhenItIsTrouble() {
        assertEquals(LaunchStage.Problem, stageOf(facts("error"), late = false))
        assertEquals(LaunchStage.Problem, stageOf(facts("starting"), late = true))
        assertEquals(LaunchStage.Problem, stageOf(facts("running"), late = true))
        // In after all: the wait is forgotten at once.
        assertEquals(LaunchStage.Connected, stageOf(facts("running", paired = true), late = true))
    }

    @Test fun aPairedWatchWhoseNodeSleptJoinsAgain() {
        assertEquals(LaunchStage.Joining, stageOf(facts("stopped", paired = true), late = false))
    }

    @Test fun aFastStartIsOneMarkAndNotAFlickerOfThree() {
        assertEquals(MARK_HOLD_MS, holdFor(LaunchStage.Joining, LaunchStage.Linking, 0))
        assertEquals(MARK_HOLD_MS - 200, holdFor(LaunchStage.Joining, LaunchStage.Linking, 200))
        assertEquals(0L, holdFor(LaunchStage.Joining, LaunchStage.Linking, 5_000))
        // Arriving and failing never wait for a mark to have had its time.
        assertEquals(0L, holdFor(LaunchStage.Joining, LaunchStage.Connected, 0))
        assertEquals(0L, holdFor(LaunchStage.Linking, LaunchStage.Connected, 0))
        assertEquals(0L, holdFor(LaunchStage.Linking, LaunchStage.Problem, 0))
    }
}

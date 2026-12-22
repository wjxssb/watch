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
        // A node that did not start is started again: not trouble until its time is up.
        assertEquals(LaunchStage.Joining, stageOf(facts("error"), late = false))
        assertEquals(LaunchStage.Problem, stageOf(facts("error"), late = true))
        assertEquals(LaunchStage.Problem, stageOf(facts("starting"), late = true))
        assertEquals(LaunchStage.Problem, stageOf(facts("running"), late = true))
        // In after all: the wait is forgotten at once.
        assertEquals(LaunchStage.Connected, stageOf(facts("running", paired = true), late = true))
    }

    @Test fun aPairedWatchWhoseNodeSleptJoinsAgain() {
        assertEquals(LaunchStage.Joining, stageOf(facts("stopped", paired = true), late = false))
    }

    /** The user, 2026-12-21: opened, the app is there; no waiting outside, no check, and a warning only when it fails. */
    @Test fun aKnownPcIsConnectedToOutOfSight() {
        for (f in listOf(facts("stopped"), facts("starting"), facts("error"), facts("running"), facts("stopped", paired = true), facts("running", paired = true)))
            assertEquals(f.toString(), false, covers(stageOf(f, late = false), known = true))
        assertEquals(true, covers(stageOf(facts("starting"), late = true), known = true))
        assertEquals(true, covers(stageOf(facts("running"), late = true), known = true))
        assertEquals(false, covers(stageOf(facts("running", paired = true), late = true), known = true))
    }

    @Test fun aNewPcIsWaitedForAndArrivingIsNotAnnounced() {
        assertEquals(true, covers(stageOf(facts("starting"), late = false), known = false))
        assertEquals(true, covers(stageOf(facts("running"), late = false), known = false))
        assertEquals(false, covers(stageOf(facts("running", paired = true), late = false), known = false))
    }
}

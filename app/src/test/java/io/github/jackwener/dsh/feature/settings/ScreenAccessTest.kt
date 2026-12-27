package io.github.jackwener.dsh.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenAccessTest {
    @Test fun connectedWinsOverHiddenRegistration() = assertEquals(ScreenAccessState.Connected,
        screenAccessState(true, false, false, false, true))
    @Test fun enabledIsNotBound() = assertEquals(ScreenAccessState.Waiting,
        screenAccessState(false, true, true, true, true))
    @Test fun noSettingsHandler() = assertEquals(ScreenAccessState.Unavailable,
        screenAccessState(false, false, false, true, false))
    @Test fun serviceMissingDoesNotProveUnsupported() = assertEquals(ScreenAccessState.Unlisted,
        screenAccessState(false, false, true, false, false))
    @Test fun unknownDoesNotBlock() = assertEquals(ScreenAccessState.Off,
        screenAccessState(false, false, null, null, false))
    @Test fun cancelledOrDeniedDoesNotGrant() = assertEquals(ScreenAccessState.NotGranted,
        screenAccessState(false, false, true, true, true))
    @Test fun normallyAvailableButOff() = assertEquals(ScreenAccessState.Off,
        screenAccessState(false, false, true, true, false))
}

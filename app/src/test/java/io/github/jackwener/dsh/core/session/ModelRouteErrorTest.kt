package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RouteUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelRouteErrorTest {
    @Test fun unavailableRouteIsNotAnEngineError() {
        assertEquals(MODEL_ROUTE_ERROR, modelRouteErrorKind(RouteUnavailableException("unavailable")))
    }

    @Test fun settingsWaitingForAnExistingRunHaveTheirOwnError() {
        assertEquals(MODEL_SETTINGS_PENDING, modelRouteErrorKind(RouteUnavailableException("pending", settingsPending = true)))
    }
}

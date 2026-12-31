package com.irvingguerra.litedash.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCameraNativeSyncTest {
    @Test
    fun nativeGestureCameraIsReflectedInSharedCameraState() {
        val camera = MapCamera()
        camera.syncNativeCamera(
            lat = -7.25,
            lon = 110.4,
            fromLat = -7.2,
            fromLon = 110.3,
            zoomLevel = 15.5,
            bearingDegrees = 123.0,
            tiltDegrees = 62.0,
        )

        assertFalse(camera.centered)
        assertEquals(15.5, camera.nativeZoomLevel!!, 0.001)
        assertEquals(62.0, camera.nativeTiltDegrees!!, 0.001)
        assertEquals(123.0f, camera.turn, 0.001f)
    }

    @Test
    fun nativeRecenterClearsGestureOverrides() {
        val camera = MapCamera()
        camera.syncNativeCamera(-7.25, 110.4, -7.2, 110.3, 15.5, 123.0, 62.0)
        camera.recenterImmediately()

        assertTrue(camera.centered)
        assertNull(camera.nativeZoomLevel)
        assertNull(camera.nativeTiltDegrees)
    }
}

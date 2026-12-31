package com.irvingguerra.litedash.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersaTilesMapSurfaceTest {
    @Test
    fun routeCoordinatesAreConvertedFromMicrodegreeLatLonToGeoJsonLonLat() {
        val geoJson = JSONObject(
            routeCollection(
                intArrayOf(
                    1_000_000, 2_000_000,
                    3_000_000, 4_000_000,
                ),
            ),
        )
        val features = geoJson.getJSONArray("features")
        val coordinates = features.getJSONObject(0)
            .getJSONObject("geometry")
            .getJSONArray("coordinates")

        assertEquals(2.0, coordinates.getJSONArray(0).getDouble(0), 0.0)
        assertEquals(1.0, coordinates.getJSONArray(0).getDouble(1), 0.0)
        assertEquals(4.0, coordinates.getJSONArray(1).getDouble(0), 0.0)
        assertEquals(3.0, coordinates.getJSONArray(1).getDouble(1), 0.0)
    }

    @Test
    fun emptyAndSinglePointRoutesProduceNoLineFeature() {
        assertTrue(JSONObject(routeCollection(null)).getJSONArray("features").length() == 0)
        assertTrue(JSONObject(routeCollection(intArrayOf(1_000_000, 2_000_000))).getJSONArray("features").length() == 0)
    }
}

package com.irvingguerra.litedash.feature.map

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * Native VersaTiles surface. This is deliberately a base-map primitive: GPS, route and vehicle
 * overlays remain owned by LiteDash until the renderer hand-off is completed.
 */
@Composable
fun VersaTilesMapSurface(
    latitude: Double,
    longitude: Double,
    zoom: Double,
    bearing: Double,
    tilt: Double,
    modifier: Modifier = Modifier,
    styleUri: String = VERSATILES_STYLE_URL,
) {
    val context = LocalContext.current
    val lifecycleOwner = context.findLifecycleOwner()
    val mapRef = remember { mutableStateOf<MapLibreMap?>(null) }
    val appliedStyle = remember { mutableStateOf(styleUri) }
    val mapView = remember(context) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            onCreate(Bundle())
            getMapAsync { map ->
                mapRef.value = map
                map.setStyle(Style.Builder().fromUri(styleUri))
                map.cameraPosition = camera(latitude, longitude, zoom, bearing, tilt)
            }
        }
    }
    val latestCamera = camera(latitude, longitude, zoom, bearing, tilt)

    AndroidView(
        modifier = modifier,
        factory = { mapView },
        update = {
            mapRef.value?.cameraPosition = latestCamera
            if (appliedStyle.value != styleUri) {
                appliedStyle.value = styleUri
                mapRef.value?.setStyle(Style.Builder().fromUri(styleUri))
            }
        },
    )

    DisposableEffect(mapView, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        lifecycleOwner?.lifecycle?.currentState?.let { state ->
            if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
            if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        }
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
            mapRef.value = null
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
}

private fun camera(
    latitude: Double,
    longitude: Double,
    zoom: Double,
    bearing: Double,
    tilt: Double,
): CameraPosition = CameraPosition.Builder()
    .target(LatLng(latitude, longitude))
    .zoom(zoom)
    .bearing(bearing)
    .tilt(tilt.coerceIn(0.0, 80.0))
    .build()

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is android.content.ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}

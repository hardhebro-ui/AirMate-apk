package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

data class CoarseLocation(
    val lat: Double,
    val lng: Double,
    val label: String
)

sealed interface LocationFetchResult {
    data class Success(val location: CoarseLocation) : LocationFetchResult
    data object PermissionDenied : LocationFetchResult
    data object LocationDisabled : LocationFetchResult
    data object Unavailable : LocationFetchResult
}

object LocationHelper {
    private const val CURRENT_LOCATION_TIMEOUT_MS = 8_000L

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isLocationEnabled(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Rounds coordinates to ~0.01° (~1.1 km grid cell) so precise user GPS coordinates
     * are never stored or exposed publicly.
     */
    fun coarsen(lat: Double, lng: Double): Pair<Double, Double> {
        val rLat = (lat * 100.0).roundToInt() / 100.0
        val rLng = (lng * 100.0).roundToInt() / 100.0
        return rLat to rLng
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCoarseLocationResult(context: Context): LocationFetchResult {
        if (!hasLocationPermission(context)) return LocationFetchResult.PermissionDenied
        if (!isLocationEnabled(context)) return LocationFetchResult.LocationDisabled

        val client = LocationServices.getFusedLocationProviderClient(context)
        val lastKnown = try {
            client.lastLocation.await()
        } catch (_: Exception) {
            null
        }
        if (lastKnown != null && lastKnown.latitude.isFinite() && lastKnown.longitude.isFinite()) {
            val (cLat, cLng) = coarsen(lastKnown.latitude, lastKnown.longitude)
            return LocationFetchResult.Success(
                CoarseLocation(
                    lat = cLat,
                    lng = cLng,
                    label = "Near you (approx. area)"
                )
            )
        }

        val cts = CancellationTokenSource()
        return try {
            val fresh = withTimeoutOrNull(CURRENT_LOCATION_TIMEOUT_MS) {
                client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token).await()
            }
            if (fresh != null && fresh.latitude.isFinite() && fresh.longitude.isFinite()) {
                val (cLat, cLng) = coarsen(fresh.latitude, fresh.longitude)
                LocationFetchResult.Success(
                    CoarseLocation(
                        lat = cLat,
                        lng = cLng,
                        label = "Near you (approx. area)"
                    )
                )
            } else {
                LocationFetchResult.Unavailable
            }
        } catch (_: Exception) {
            LocationFetchResult.Unavailable
        } finally {
            cts.cancel()
        }
    }

    suspend fun fetchCoarseLocation(context: Context): CoarseLocation? =
        (fetchCoarseLocationResult(context) as? LocationFetchResult.Success)?.location

    fun isValidCoordinatePair(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        if (!isValidCoordinatePair(lat1, lng1) || !isValidCoordinatePair(lat2, lng2)) {
            return Double.NaN
        }
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = (sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLng / 2) * sin(dLng / 2)).coerceIn(0.0, 1.0)
        val c = 2 * atan2(sqrt(a), sqrt((1.0 - a).coerceIn(0.0, 1.0)))
        val km = r * c
        return if (km.isFinite()) (km * 10.0).roundToInt() / 10.0 else Double.NaN
    }
}

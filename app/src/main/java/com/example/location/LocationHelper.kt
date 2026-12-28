package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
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
    private const val CURRENT_LOCATION_TIMEOUT_MS = 6_000L
    private const val DEFAULT_FALLBACK_LAT = 37.7749
    private const val DEFAULT_FALLBACK_LNG = -122.4194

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

    /**
     * Rounds public event map pins to ~0.001° (~110 m block precision) so dropped venue pins
     * remain accurate while avoiding exact door/home GPS exposure.
     */
    fun coarsenEventPin(lat: Double, lng: Double): Pair<Double, Double> {
        val rLat = (lat * 1000.0).roundToInt() / 1000.0
        val rLng = (lng * 1000.0).roundToInt() / 1000.0
        return rLat to rLng
    }

    fun isLikelyDefaultFallback(lat: Double, lng: Double): Boolean {
        if (!isValidCoordinatePair(lat, lng)) return false
        return kotlin.math.abs(lat - DEFAULT_FALLBACK_LAT) < 0.015 &&
            kotlin.math.abs(lng - DEFAULT_FALLBACK_LNG) < 0.015
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCoarseLocationResult(context: Context): LocationFetchResult =
        fetchLocationResultInternal(context, venuePrecision = false)

    @SuppressLint("MissingPermission")
    suspend fun fetchEventPinLocationResult(context: Context): LocationFetchResult =
        fetchLocationResultInternal(context, venuePrecision = true)

    @SuppressLint("MissingPermission")
    private suspend fun fetchLocationResultInternal(
        context: Context,
        venuePrecision: Boolean
    ): LocationFetchResult {
        if (!hasLocationPermission(context)) return LocationFetchResult.PermissionDenied
        if (!isLocationEnabled(context)) return LocationFetchResult.LocationDisabled

        val client = LocationServices.getFusedLocationProviderClient(context)
        val lastKnown = try {
            client.lastLocation.await()
        } catch (_: Exception) {
            null
        }
        if (lastKnown != null && isValidCoordinatePair(lastKnown.latitude, lastKnown.longitude)) {
            return buildCoarseSuccess(lastKnown.latitude, lastKnown.longitude, venuePrecision)
        }

        // Try balanced power first, then fall back to high accuracy (always coarsened immediately).
        val priorities = listOf(
            Priority.PRIORITY_BALANCED_POWER_ACCURACY,
            Priority.PRIORITY_HIGH_ACCURACY
        )
        for (priority in priorities) {
            val cts = CancellationTokenSource()
            val fresh = try {
                withTimeoutOrNull(CURRENT_LOCATION_TIMEOUT_MS) {
                    client.getCurrentLocation(priority, cts.token).await()
                }
            } catch (_: Exception) {
                null
            } finally {
                cts.cancel()
            }
            if (fresh != null && isValidCoordinatePair(fresh.latitude, fresh.longitude)) {
                return buildCoarseSuccess(fresh.latitude, fresh.longitude, venuePrecision)
            }
        }

        // Final fallback to LocationManager last-known fix if Fused Location returns null.
        val managerLastKnown = getBestManagerLastKnownLocation(context)
        if (managerLastKnown != null && isValidCoordinatePair(managerLastKnown.first, managerLastKnown.second)) {
            return buildCoarseSuccess(managerLastKnown.first, managerLastKnown.second, venuePrecision)
        }

        return LocationFetchResult.Unavailable
    }

    private fun buildCoarseSuccess(
        lat: Double,
        lng: Double,
        venuePrecision: Boolean = false
    ): LocationFetchResult.Success {
        val (cLat, cLng) = if (venuePrecision) coarsenEventPin(lat, lng) else coarsen(lat, lng)
        return LocationFetchResult.Success(
            CoarseLocation(
                lat = cLat,
                lng = cLng,
                label = if (venuePrecision) "Current location (~100 m)" else "Near you (approx. area)"
            )
        )
    }

    @Suppress("DEPRECATION")
    suspend fun reverseGeocodeAreaLabel(context: Context, lat: Double, lng: Double): String? {
        if (!isValidCoordinatePair(lat, lng)) return null
        if (!Geocoder.isPresent()) return null
        return withContext(Dispatchers.IO) {
            try {
                val geocoder = Geocoder(context.applicationContext, Locale.getDefault())
                val address: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    withTimeoutOrNull(4_000L) {
                        suspendCancellableCoroutine { cont ->
                            geocoder.getFromLocation(lat, lng, 1, object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<Address>) {
                                    if (cont.isActive) cont.resume(addresses.firstOrNull())
                                }

                                override fun onError(errorMessage: String?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            })
                        }
                    }
                } else {
                    geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
                }
                address?.let { formatAreaLabel(it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun formatAreaLabel(address: Address): String? {
        val sub = address.subLocality?.trim()?.takeIf { it.isNotEmpty() }
        val locality = address.locality?.trim()?.takeIf { it.isNotEmpty() }
            ?: address.subAdminArea?.trim()?.takeIf { it.isNotEmpty() }
        val feature = address.featureName?.trim()?.takeIf {
            it.isNotEmpty() && !it.all { ch -> ch.isDigit() || ch == '-' || ch == ' ' }
        }
        val combined = listOfNotNull(sub ?: feature, locality)
            .distinct()
            .joinToString(", ")
            .take(100)
        return combined.ifBlank { null }
    }

    @SuppressLint("MissingPermission")
    private fun getBestManagerLastKnownLocation(context: Context): Pair<Double, Double>? {
        return try {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOf(
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            val best = providers
                .mapNotNull { provider ->
                    runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
                }
                .filter { isValidCoordinatePair(it.latitude, it.longitude) }
                .maxByOrNull { it.time }
            best?.let { it.latitude to it.longitude }
        } catch (_: Exception) {
            null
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

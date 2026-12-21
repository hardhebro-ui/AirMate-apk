package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.tasks.await

data class CoarseLocation(
    val lat: Double,
    val lng: Double,
    val label: String
)

object LocationHelper {
    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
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
    suspend fun fetchCoarseLocation(context: Context): CoarseLocation? {
        if (!hasLocationPermission(context)) return null
        return try {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val loc = client.lastLocation.await() ?: return null
            val (cLat, cLng) = coarsen(loc.latitude, loc.longitude)
            CoarseLocation(
                lat = cLat,
                lng = cLng,
                label = "Near you (approx. area)"
            )
        } catch (_: Exception) {
            null
        }
    }

    fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLng / 2) * sin(dLng / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return ((r * c) * 10.0).roundToInt() / 10.0
    }
}

package com.example.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationAccuracyPolicyTest {

    @Test
    fun selectRecommendedZoom_preciseAccurate_returnsCloseStreetZoom() {
        assertEquals(
            18.5f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 8f),
            0.001f
        )
        assertEquals(
            18.0f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 25f),
            0.001f
        )
        assertEquals(
            17.2f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 60f),
            0.001f
        )
    }

    @Test
    fun selectRecommendedZoom_preciseCoarseIndoors_scalesSafelyWithinBounds() {
        assertEquals(
            16.4f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 140f),
            0.001f
        )
        assertEquals(
            15.4f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 250f),
            0.001f
        )
        assertEquals(
            14.5f,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, 800f),
            0.001f
        )
        val unknownAcc = LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, null)
        assertTrue(unknownAcc in LocationAccuracyPolicy.MIN_MY_LOCATION_ZOOM..LocationAccuracyPolicy.MAX_MY_LOCATION_ZOOM)
        val nanAcc = LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.PRECISE, Float.NaN)
        assertEquals(16.5f, nanAcc, 0.001f)
    }

    @Test
    fun selectRecommendedZoom_approximateAndNone_respectPermissionLevel() {
        assertEquals(
            LocationAccuracyPolicy.APPROXIMATE_ZOOM,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.APPROXIMATE, 1500f),
            0.001f
        )
        assertEquals(
            LocationAccuracyPolicy.DEFAULT_DISCOVERY_ZOOM,
            LocationAccuracyPolicy.selectRecommendedZoom(LocationPermissionLevel.NONE, 10f),
            0.001f
        )
    }

    @Test
    fun isUsableCachedFix_rejectsStaleNegativeAndInvalidCoordinates() {
        val stale = LocationFixSample(
            lat = 12.9716,
            lng = 77.5946,
            accuracyMeters = 15f,
            ageMillis = LocationAccuracyPolicy.MAX_CACHED_AGE_MS + 1L,
            provider = "gps"
        )
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(stale, LocationPermissionLevel.PRECISE))

        val negativeAge = stale.copy(ageMillis = -5L)
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(negativeAge, LocationPermissionLevel.PRECISE))

        val invalidCoords = stale.copy(lat = Double.NaN, ageMillis = 10_000L)
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(invalidCoords, LocationPermissionLevel.PRECISE))

        val outOfRange = stale.copy(lng = 185.0, ageMillis = 10_000L)
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(outOfRange, LocationPermissionLevel.PRECISE))

        val nonePermission = stale.copy(ageMillis = 5_000L)
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(nonePermission, LocationPermissionLevel.NONE))
    }

    @Test
    fun isUsableCachedFix_enforcesAccuracyThresholdsByPermissionLevel() {
        val preciseAcceptable = LocationFixSample(12.9716, 77.5946, 95f, 30_000L, "fused")
        assertTrue(LocationAccuracyPolicy.isUsableCachedFix(preciseAcceptable, LocationPermissionLevel.PRECISE))

        val preciseTooCoarse = LocationFixSample(12.9716, 77.5946, 150f, 30_000L, "network")
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(preciseTooCoarse, LocationPermissionLevel.PRECISE))

        val approxAcceptable = LocationFixSample(12.9716, 77.5946, 2_000f, 60_000L, "fused")
        assertTrue(LocationAccuracyPolicy.isUsableCachedFix(approxAcceptable, LocationPermissionLevel.APPROXIMATE))

        val approxTooCoarse = LocationFixSample(12.9716, 77.5946, 4_500f, 60_000L, "network")
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(approxTooCoarse, LocationPermissionLevel.APPROXIMATE))

        val missingAccuracy = LocationFixSample(12.9716, 77.5946, null, 5_000L, "fused")
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(missingAccuracy, LocationPermissionLevel.PRECISE))
        assertFalse(LocationAccuracyPolicy.isUsableCachedFix(missingAccuracy, LocationPermissionLevel.APPROXIMATE))
    }

    @Test
    fun isAccurateEnoughToStopSearching_requiresFreshAndGoodAccuracy() {
        val freshAccurate = LocationFixSample(12.9716, 77.5946, 20f, 10_000L, "gps")
        assertTrue(LocationAccuracyPolicy.isAccurateEnoughToStopSearching(freshAccurate, LocationPermissionLevel.PRECISE))

        val oldAccurate = freshAccurate.copy(ageMillis = LocationAccuracyPolicy.MAX_FRESH_AGE_MS + 1_000L)
        assertFalse(LocationAccuracyPolicy.isAccurateEnoughToStopSearching(oldAccurate, LocationPermissionLevel.PRECISE))

        val freshModerate = freshAccurate.copy(accuracyMeters = 65f)
        assertFalse(LocationAccuracyPolicy.isAccurateEnoughToStopSearching(freshModerate, LocationPermissionLevel.PRECISE))

        val approxFresh = LocationFixSample(12.9716, 77.5946, 1_800f, 20_000L, "network")
        assertTrue(LocationAccuracyPolicy.isAccurateEnoughToStopSearching(approxFresh, LocationPermissionLevel.APPROXIMATE))
    }

    @Test
    fun isLowAccuracy_onlyFlagsPreciseModePoorOrMissingFixes() {
        assertFalse(LocationAccuracyPolicy.isLowAccuracy(40f, LocationPermissionLevel.PRECISE))
        assertFalse(LocationAccuracyPolicy.isLowAccuracy(120f, LocationPermissionLevel.PRECISE))
        assertTrue(LocationAccuracyPolicy.isLowAccuracy(121f, LocationPermissionLevel.PRECISE))
        assertTrue(LocationAccuracyPolicy.isLowAccuracy(null, LocationPermissionLevel.PRECISE))
        assertTrue(LocationAccuracyPolicy.isLowAccuracy(Float.POSITIVE_INFINITY, LocationPermissionLevel.PRECISE))
        assertFalse(LocationAccuracyPolicy.isLowAccuracy(2_000f, LocationPermissionLevel.APPROXIMATE))
        assertFalse(LocationAccuracyPolicy.isLowAccuracy(null, LocationPermissionLevel.NONE))
    }

    @Test
    fun pickBestFix_prefersFreshThenTighterAccuracyThenNewerTimestamp() {
        val olderSuperAccurate = LocationFixSample(12.9716, 77.5946, 5f, 90_000L, "gps_cache")
        val freshNetwork = LocationFixSample(12.9720, 77.5950, 80f, 12_000L, "network")
        val freshGps = LocationFixSample(12.9717, 77.5947, 18f, 20_000L, "gps")
        val freshGpsNewerSameAcc = LocationFixSample(12.9718, 77.5948, 18f, 8_000L, "gps")
        val staleGps = LocationFixSample(12.9700, 77.5900, 4f, LocationAccuracyPolicy.MAX_CACHED_AGE_MS + 500L, "gps")

        val picked = LocationAccuracyPolicy.pickBestFix(
            listOf(olderSuperAccurate, freshNetwork, freshGps, freshGpsNewerSameAcc, staleGps),
            LocationPermissionLevel.PRECISE
        )
        assertNotNull(picked)
        assertEquals(freshGpsNewerSameAcc, picked)

        // When only stale or invalid candidates exist, return null instead of lying to the user.
        assertNull(
            LocationAccuracyPolicy.pickBestFix(
                listOf(staleGps, LocationFixSample(Double.NaN, 77.0, 10f, 1_000L)),
                LocationPermissionLevel.PRECISE
            )
        )
        assertNull(
            LocationAccuracyPolicy.pickBestFix(
                listOf(freshGps),
                LocationPermissionLevel.NONE
            )
        )
    }

    @Test
    fun toLocalDeviceLocation_preservesExactLocalFixAndComputesZoomAndFlags() {
        val sample = LocationFixSample(
            lat = 12.971623,
            lng = 77.594612,
            accuracyMeters = 14.5f,
            ageMillis = 4_000L,
            provider = "fused"
        )
        val local = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = sample,
            permissionLevel = LocationPermissionLevel.PRECISE,
            isFromCache = false
        )
        assertEquals(12.971623, local.lat, 0.0)
        assertEquals(77.594612, local.lng, 0.0)
        assertEquals(14.5f, local.accuracyMeters ?: -1f, 0.001f)
        assertFalse(local.isLowAccuracy)
        assertFalse(local.isFromCache)
        assertEquals(18.5f, local.recommendedZoom, 0.001f)

        val badAcc = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = sample.copy(accuracyMeters = -1f),
            permissionLevel = LocationPermissionLevel.PRECISE,
            isFromCache = true
        )
        assertNull(badAcc.accuracyMeters)
        assertTrue(badAcc.isLowAccuracy)
        assertTrue(badAcc.isFromCache)
    }

    @Test
    fun privacyCoarsening_neverExposesExactRawGpsCoordinates() {
        val rawLat = 12.9716234
        val rawLng = 77.5946128

        val (publicLat, publicLng) = LocationHelper.coarsen(rawLat, rawLng)
        assertNotEquals(rawLat, publicLat, 0.0001)
        assertNotEquals(rawLng, publicLng, 0.0001)
        assertEquals(12.97, publicLat, 0.00001)
        assertEquals(77.59, publicLng, 0.00001)

        val (pinLat, pinLng) = LocationHelper.coarsenEventPin(rawLat, rawLng)
        assertNotEquals(rawLat, pinLat, 0.00001)
        assertNotEquals(rawLng, pinLng, 0.00001)
        assertEquals(12.972, pinLat, 0.00001)
        assertEquals(77.595, pinLng, 0.00001)

        // Verify local vs coarsened offset can be hundreds of meters (~0.5–0.8 km)
        val offsetKm = LocationHelper.haversineKm(rawLat, rawLng, publicLat, publicLng)
        assertTrue("Expected non-zero privacy offset between raw fix and public grid, got $offsetKm", offsetKm > 0.0)
    }

    @Test
    fun locationHelper_validatesCoordinatesAndFallbackDetection() {
        assertTrue(LocationHelper.isValidCoordinatePair(0.0, 0.0))
        assertTrue(LocationHelper.isValidCoordinatePair(-90.0, 180.0))
        assertFalse(LocationHelper.isValidCoordinatePair(91.0, 0.0))
        assertFalse(LocationHelper.isValidCoordinatePair(0.0, -181.0))
        assertFalse(LocationHelper.isValidCoordinatePair(Double.POSITIVE_INFINITY, 0.0))
        assertTrue(LocationHelper.haversineKm(Double.NaN, 0.0, 12.0, 77.0).isNaN())

        assertTrue(LocationHelper.isLikelyDefaultFallback(37.7749, -122.4194))
        assertFalse(LocationHelper.isLikelyDefaultFallback(12.97, 77.59))
    }

    @Test
    fun isUsableFallbackCachedFix_acceptsBoundedIndoorFixesAndRejectsExtremeOrInvalid() {
        val indoorWifi = LocationFixSample(
            lat = 12.9716,
            lng = 77.5946,
            accuracyMeters = 350f,
            ageMillis = 10 * 60_000L,
            provider = "network"
        )
        assertTrue(LocationAccuracyPolicy.isUsableFallbackCachedFix(indoorWifi, LocationPermissionLevel.PRECISE))

        val olderCoarse = indoorWifi.copy(accuracyMeters = 2_500f, ageMillis = 25 * 60_000L)
        assertTrue(LocationAccuracyPolicy.isUsableFallbackCachedFix(olderCoarse, LocationPermissionLevel.PRECISE))

        val tooOld = indoorWifi.copy(ageMillis = LocationAccuracyPolicy.MAX_FALLBACK_CACHED_AGE_MS + 1L)
        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(tooOld, LocationPermissionLevel.PRECISE))

        val tooCoarse = indoorWifi.copy(accuracyMeters = LocationAccuracyPolicy.FALLBACK_MAX_ACCURACY_METERS + 1f)
        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(tooCoarse, LocationPermissionLevel.PRECISE))

        val missingAcc = indoorWifi.copy(accuracyMeters = null)
        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(missingAcc, LocationPermissionLevel.PRECISE))

        val negAge = indoorWifi.copy(ageMillis = -100L)
        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(negAge, LocationPermissionLevel.PRECISE))

        val badCoords = indoorWifi.copy(lat = Double.NaN)
        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(badCoords, LocationPermissionLevel.PRECISE))

        assertFalse(LocationAccuracyPolicy.isUsableFallbackCachedFix(indoorWifi, LocationPermissionLevel.NONE))
    }

    @Test
    fun pickBestFallbackFix_prefersRecentThenTighterAccuracyAndAcceptsIndoorOnlyCandidate() {
        val staleAccurate = LocationFixSample(12.9700, 77.5900, 12f, 15 * 60_000L, "gps")
        val recentCoarse = LocationFixSample(12.9720, 77.5950, 280f, 90_000L, "network")
        val staleCoarse = LocationFixSample(12.9730, 77.5960, 800f, 12 * 60_000L, "network")

        // When both exist, prefer the recent fix (<= 2 min) over a stale fix.
        assertEquals(
            recentCoarse,
            LocationAccuracyPolicy.pickBestFallbackFix(
                listOf(staleAccurate, staleCoarse, recentCoarse),
                LocationPermissionLevel.PRECISE
            )
        )

        // When only stale valid indoor/Wi-Fi fixes exist, return the best one instead of null.
        assertEquals(
            staleAccurate,
            LocationAccuracyPolicy.pickBestFallbackFix(
                listOf(staleCoarse, staleAccurate),
                LocationPermissionLevel.PRECISE
            )
        )
    }

    @Test
    fun toLocalDeviceLocation_capsZoomForStaleCachedFallbackFixes() {
        val staleAccurate = LocationFixSample(
            lat = 12.9716,
            lng = 77.5946,
            accuracyMeters = 10f,
            ageMillis = 8 * 60_000L,
            provider = "fused_cache"
        )
        val localStale = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = staleAccurate,
            permissionLevel = LocationPermissionLevel.PRECISE,
            isFromCache = true
        )
        assertTrue(localStale.isFromCache)
        assertEquals(LocationAccuracyPolicy.FALLBACK_STALE_ZOOM, localStale.recommendedZoom, 0.001f)

        // Fresh fix with same accuracy keeps close street-level zoom.
        val localFresh = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = staleAccurate.copy(ageMillis = 5_000L),
            permissionLevel = LocationPermissionLevel.PRECISE,
            isFromCache = false
        )
        assertEquals(18.5f, localFresh.recommendedZoom, 0.001f)
    }

    @Test
    fun formatFixAgeLabel_formatsMinutesAndHoursCleanly() {
        assertEquals("< 1 min", LocationAccuracyPolicy.formatFixAgeLabel(0L))
        assertEquals("< 1 min", LocationAccuracyPolicy.formatFixAgeLabel(45_000L))
        assertEquals("5 min", LocationAccuracyPolicy.formatFixAgeLabel(5 * 60_000L))
        assertEquals("3 hr", LocationAccuracyPolicy.formatFixAgeLabel(3 * 60 * 60_000L))
        assertEquals("< 1 min", LocationAccuracyPolicy.formatFixAgeLabel(-5_000L))
    }

    @Test
    fun isUsableLastResortFix_acceptsOlderOrMissingAccuracyButRejectsExtremeAndInvalid() {
        val sixHourWifi = LocationFixSample(12.9716, 77.5946, 500f, 6 * 60 * 60_000L, "network")
        assertTrue(LocationAccuracyPolicy.isUsableLastResortFix(sixHourWifi, LocationPermissionLevel.PRECISE))

        val noAccuracy = sixHourWifi.copy(accuracyMeters = null)
        assertTrue(LocationAccuracyPolicy.isUsableLastResortFix(noAccuracy, LocationPermissionLevel.PRECISE))

        val tooOld = sixHourWifi.copy(ageMillis = LocationAccuracyPolicy.MAX_LAST_RESORT_AGE_MS + 1L)
        assertFalse(LocationAccuracyPolicy.isUsableLastResortFix(tooOld, LocationPermissionLevel.PRECISE))

        val tooWide = sixHourWifi.copy(accuracyMeters = LocationAccuracyPolicy.LAST_RESORT_MAX_ACCURACY_METERS + 1f)
        assertFalse(LocationAccuracyPolicy.isUsableLastResortFix(tooWide, LocationPermissionLevel.PRECISE))

        val nanLat = sixHourWifi.copy(lat = Double.NaN)
        assertFalse(LocationAccuracyPolicy.isUsableLastResortFix(nanLat, LocationPermissionLevel.PRECISE))

        assertFalse(LocationAccuracyPolicy.isUsableLastResortFix(sixHourWifi, LocationPermissionLevel.NONE))
    }

    @Test
    fun pickBestLastResortFix_and_zoomCap_preferRecentAndAvoidFakeStreetZoom() {
        val older = LocationFixSample(12.9700, 77.5900, 50f, 4 * 60 * 60_000L, "gps")
        val withinHalfHour = LocationFixSample(12.9720, 77.5950, 400f, 15 * 60_000L, "network")
        assertEquals(
            withinHalfHour,
            LocationAccuracyPolicy.pickBestLastResortFix(
                listOf(older, withinHalfHour),
                LocationPermissionLevel.PRECISE
            )
        )

        val local = LocationAccuracyPolicy.toLocalDeviceLocation(
            sample = older,
            permissionLevel = LocationPermissionLevel.PRECISE,
            isFromCache = true
        )
        assertEquals(LocationAccuracyPolicy.LAST_RESORT_ZOOM, local.recommendedZoom, 0.001f)
    }

    @Test
    fun shouldStopParallelRace_stopsImmediatelyForAccurateFixAndWaitsSettleWindowForCoarseFix() {
        val sharpGps = LocationFixSample(12.9716, 77.5946, 18f, 3_000L, "gps")
        val coarseWifi = LocationFixSample(12.9720, 77.5950, 220f, 5_000L, "network")
        val staleOnly = LocationFixSample(12.9700, 77.5900, 30f, 10 * 60_000L, "fused_cache")

        assertFalse(
            LocationAccuracyPolicy.shouldStopParallelRace(emptyList(), null, LocationPermissionLevel.PRECISE)
        )
        assertTrue(
            LocationAccuracyPolicy.shouldStopParallelRace(listOf(sharpGps), 0L, LocationPermissionLevel.PRECISE)
        )
        assertFalse(
            LocationAccuracyPolicy.shouldStopParallelRace(
                listOf(coarseWifi),
                LocationAccuracyPolicy.PARALLEL_ACQUIRE_SETTLE_MS - 1L,
                LocationPermissionLevel.PRECISE
            )
        )
        assertTrue(
            LocationAccuracyPolicy.shouldStopParallelRace(
                listOf(coarseWifi),
                LocationAccuracyPolicy.PARALLEL_ACQUIRE_SETTLE_MS,
                LocationPermissionLevel.PRECISE
            )
        )
        // Stale-only fix should not prematurely cancel a live GPS cold start.
        assertFalse(
            LocationAccuracyPolicy.shouldStopParallelRace(
                listOf(staleOnly),
                LocationAccuracyPolicy.PARALLEL_ACQUIRE_SETTLE_MS + 1_000L,
                LocationPermissionLevel.PRECISE
            )
        )
    }

    @Test
    fun pickBestAnyFix_fallsThroughRecentToFallbackToLastResort() {
        val lastResort = LocationFixSample(12.9700, 77.5900, null, 4 * 60 * 60_000L, "passive")
        val fallback = LocationFixSample(12.9710, 77.5910, 800f, 15 * 60_000L, "network")
        val recent = LocationFixSample(12.9720, 77.5920, 120f, 30_000L, "fused")

        assertEquals(
            recent,
            LocationAccuracyPolicy.pickBestAnyFix(listOf(lastResort, fallback, recent), LocationPermissionLevel.PRECISE)
        )
        assertEquals(
            fallback,
            LocationAccuracyPolicy.pickBestAnyFix(listOf(lastResort, fallback), LocationPermissionLevel.PRECISE)
        )
        assertEquals(
            lastResort,
            LocationAccuracyPolicy.pickBestAnyFix(listOf(lastResort), LocationPermissionLevel.PRECISE)
        )
    }
}

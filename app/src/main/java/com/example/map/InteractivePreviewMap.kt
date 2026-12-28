package com.example.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.activities.categoryColor
import com.example.activities.categoryIcon
import com.example.common.SaathAvatar
import com.example.domain.EventLifecycle
import com.example.domain.EventLifecycleInfo
import com.example.models.DistanceFilter
import com.example.models.MapMarkerItem
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathNavy
import com.example.ui.theme.SunsetGold
import com.example.ui.theme.SunsetIndigo
import com.example.ui.theme.SunsetMagenta
import com.example.ui.theme.SunsetRed
import kotlin.math.roundToInt

@Composable
fun InteractivePreviewMap(
    markers: List<MapMarkerItem>,
    centerLat: Double,
    centerLng: Double,
    distanceFilter: DistanceFilter,
    recenterTrigger: Int,
    onMarkerClick: (MapMarkerItem) -> Unit,
    onSetupBannerClick: () -> Unit,
    nowMillis: Long = System.currentTimeMillis(),
    modifier: Modifier = Modifier
) {
    val extended = LocalSaathColors.current
    val density = LocalDensity.current

    var scale by remember(recenterTrigger) { mutableFloatStateOf(1.1f) }
    var panOffset by remember(recenterTrigger) { mutableStateOf(Offset.Zero) }
    val animatedScale by animateFloatAsState(
        targetValue = scale,
        animationSpec = spring(stiffness = 400f),
        label = "mapScale"
    )

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(0.75f, 3.2f)
        panOffset = Offset(
            x = (panOffset.x + panChange.x).coerceIn(-650f, 650f),
            y = (panOffset.y + panChange.y).coerceIn(-650f, 650f)
        )
    }

    val clusters = remember(markers, scale) {
        clusterMarkers(markers, scale)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(extended.mapBase)
            .transformable(state = transformState)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = if (scale >= 2.2f) 1.05f else (scale * 1.45f).coerceAtMost(3.0f)
                    }
                )
            }
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val centerPx = Offset(widthPx / 2f, heightPx / 2f)

        // Stylized Vector City Map Canvas (roads, waterfront, parks, buildings, radius ring)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val ox = panOffset.x
            val oy = panOffset.y
            val s = animatedScale

            fun pt(nx: Float, ny: Float): Offset =
                Offset(centerPx.x + ox + (nx * widthPx * 0.6f * s), centerPx.y + oy + (ny * heightPx * 0.6f * s))

            // Waterfront bay along right & top-right edge
            val waterPath = Path().apply {
                val p1 = pt(0.55f, -1.6f)
                val p2 = pt(1.9f, -1.6f)
                val p3 = pt(1.9f, 1.6f)
                val p4 = pt(0.88f, 1.6f)
                val p5 = pt(0.68f, 0.55f)
                val p6 = pt(0.76f, -0.25f)
                val p7 = pt(0.45f, -0.85f)
                moveTo(p1.x, p1.y)
                lineTo(p2.x, p2.y)
                lineTo(p3.x, p3.y)
                lineTo(p4.x, p4.y)
                lineTo(p5.x, p5.y)
                lineTo(p6.x, p6.y)
                lineTo(p7.x, p7.y)
                close()
            }
            drawPath(path = waterPath, color = extended.mapWater)

            // Parks & green plazas
            val parkRects = listOf(
                Triple(-0.62f, -0.58f, 0.42f to 0.34f),
                Triple(-0.48f, 0.25f, 0.34f to 0.28f),
                Triple(0.18f, -0.82f, 0.32f to 0.22f),
                Triple(-0.98f, 0.05f, 0.28f to 0.46f)
            )
            parkRects.forEach { (nx, ny, dim) ->
                val tl = pt(nx, ny)
                drawRoundRect(
                    color = extended.mapPark,
                    topLeft = tl,
                    size = Size(dim.first * widthPx * 0.6f * s, dim.second * heightPx * 0.6f * s),
                    cornerRadius = CornerRadius(24f * s, 24f * s)
                )
            }

            // Subtle architectural building blocks
            val blocks = listOf(
                -0.12f to -0.35f, 0.08f to -0.32f, 0.28f to -0.22f,
                -0.14f to 0.04f, 0.14f to 0.08f, 0.34f to 0.12f,
                -0.06f to 0.38f, 0.22f to 0.42f, -0.78f to -0.18f
            )
            blocks.forEach { (bx, by) ->
                val bp = pt(bx, by)
                drawRoundRect(
                    color = extended.mapBuilding,
                    topLeft = bp,
                    size = Size(widthPx * 0.10f * s, heightPx * 0.045f * s),
                    cornerRadius = CornerRadius(10f * s, 10f * s)
                )
            }

            // Minor grid streets
            for (i in -5..5) {
                val f = i * 0.22f
                drawLine(
                    color = extended.mapRoadMinor,
                    start = pt(-1.6f, f),
                    end = pt(0.85f, f),
                    strokeWidth = 4f * s
                )
                drawLine(
                    color = extended.mapRoadMinor,
                    start = pt(f, -1.6f),
                    end = pt(f, 1.6f),
                    strokeWidth = 4f * s
                )
            }

            // Major arterial avenues
            drawLine(
                color = extended.mapRoadMajor,
                start = pt(-1.5f, 0.45f),
                end = pt(1.2f, -0.55f),
                strokeWidth = 11f * s,
                cap = StrokeCap.Round
            )
            drawLine(
                color = extended.mapRoadMajor,
                start = pt(-0.22f, -1.5f),
                end = pt(0.18f, 1.5f),
                strokeWidth = 10f * s,
                cap = StrokeCap.Round
            )
            drawLine(
                color = extended.mapRoadMajor,
                start = pt(-1.5f, -0.12f),
                end = pt(0.95f, 0.15f),
                strokeWidth = 8f * s,
                cap = StrokeCap.Round
            )

            // Active distance radius ring around user anchor
            val radiusFactor = when (distanceFilter) {
                DistanceFilter.KM_1 -> 0.20f
                DistanceFilter.KM_5 -> 0.38f
                DistanceFilter.KM_10 -> 0.54f
                DistanceFilter.KM_25 -> 0.72f
            }
            val userPos = pt(0f, 0f)
            val ringRadius = (widthPx.coerceAtMost(heightPx) * radiusFactor * s).coerceAtLeast(60f)
            drawCircle(
                color = SunsetIndigo.copy(alpha = 0.08f),
                radius = ringRadius,
                center = userPos
            )
            drawCircle(
                color = SunsetIndigo.copy(alpha = 0.52f),
                radius = ringRadius,
                center = userPos,
                style = Stroke(
                    width = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f)
                )
            )

            // Current-user privacy-safe pulsing anchor
            drawCircle(color = SunsetMagenta.copy(alpha = 0.22f), radius = 28f, center = userPos)
            drawCircle(color = Color.White, radius = 14f, center = userPos)
            drawCircle(color = SunsetMagenta, radius = 9f, center = userPos)
        }

        // Convert lat/lng delta into screen coordinates scaled accurately to the active radius ring
        val radiusFactor = when (distanceFilter) {
            DistanceFilter.KM_1 -> 0.20f
            DistanceFilter.KM_5 -> 0.38f
            DistanceFilter.KM_10 -> 0.54f
            DistanceFilter.KM_25 -> 0.72f
        }
        val ringRadiusPx = (widthPx.coerceAtMost(heightPx) * radiusFactor * animatedScale).coerceAtLeast(60f)
        val safeCosLat = kotlin.math.cos(Math.toRadians(centerLat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.15)
        val degPerKmLat = 1.0 / 111.32
        val degPerKmLng = 1.0 / (111.32 * safeCosLat)
        val radiusDegLat = distanceFilter.km.toDouble() * degPerKmLat
        val radiusDegLng = distanceFilter.km.toDouble() * degPerKmLng

        fun project(lat: Double, lng: Double): Offset {
            val nx = ((lng - centerLng) / radiusDegLng).toFloat()
            val ny = (-(lat - centerLat) / radiusDegLat).toFloat()
            return Offset(
                x = centerPx.x + panOffset.x + (nx * ringRadiusPx),
                y = centerPx.y + panOffset.y + (ny * ringRadiusPx)
            )
        }

        // Place interactive clusters & markers
        clusters.forEach { cluster ->
            val pos = project(cluster.centerLat, cluster.centerLng)
            val markerSizePx = with(density) { 48.dp.toPx() }
            if (pos.x < -markerSizePx || pos.x > widthPx + markerSizePx || pos.y < -markerSizePx || pos.y > heightPx + markerSizePx) {
                return@forEach
            }
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (pos.x - markerSizePx / 2f).roundToInt(),
                            (pos.y - markerSizePx / 2f).roundToInt()
                        )
                    }
                    .zIndex(if (cluster.isCluster) 2f else 1f)
            ) {
                if (cluster.isCluster) {
                    ClusterBadge(
                        count = cluster.items.size,
                        onClick = {
                            scale = (scale * 1.6f).coerceAtMost(3.0f)
                            panOffset = Offset(
                                x = panOffset.x - (pos.x - centerPx.x) * 0.5f,
                                y = panOffset.y - (pos.y - centerPx.y) * 0.5f
                            )
                        }
                    )
                } else {
                    when (val item = cluster.items.first()) {
                        is MapMarkerItem.EventMarker -> EventMapPin(
                            category = item.event.category,
                            lifecycle = if (item.event.sampleData) null else EventLifecycle.evaluate(item.event, nowMillis),
                            onClick = { onMarkerClick(item) }
                        )
                        is MapMarkerItem.ActivityMarker -> ActivityMapPin(
                            category = item.activity.category,
                            onClick = { onMarkerClick(item) }
                        )
                        is MapMarkerItem.PersonMarker -> PersonMapPin(
                            initials = item.availability.sampleAvatarInitials,
                            photoUrl = item.availability.photoUrl,
                            accentColor = Color(item.availability.sampleAvatarColorHex),
                            onClick = { onMarkerClick(item) }
                        )
                    }
                }
            }
        }

        // Subtle floating setup notice explaining preview mode vs live Google Maps API
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 22.dp)
                .clickable(onClick = onSetupBannerClick),
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = "Map setup info",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Preview Map • ${distanceFilter.label} • Tap for setup",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun ClusterBadge(
    count: Int,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = SaathNavy,
        border = androidx.compose.foundation.BorderStroke(2.5.dp, SunsetMagenta),
        shadowElevation = 6.dp
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "NEAR",
                style = MaterialTheme.typography.labelSmall,
                color = SunsetGold
            )
        }
    }
}

@Composable
private fun EventMapPin(
    category: String,
    lifecycle: EventLifecycleInfo? = null,
    onClick: () -> Unit
) {
    val accent = categoryColor(category)
    val isTerminal = lifecycle?.isTerminal == true
    val pinColor = if (isTerminal) accent.copy(alpha = 0.52f) else accent
    val a11yLabel = if (lifecycle != null) {
        "$category event marker, ${lifecycle.label}"
    } else {
        "$category event marker"
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .size(40.dp)
                .shadow(if (isTerminal) 2.dp else 5.dp, RoundedCornerShape(14.dp)),
            shape = RoundedCornerShape(14.dp),
            color = pinColor,
            border = androidx.compose.foundation.BorderStroke(
                2.dp,
                if (isTerminal) Color.White.copy(alpha = 0.72f) else Color.White
            )
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = categoryIcon(category),
                    contentDescription = a11yLabel,
                    tint = Color.White,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
        if (lifecycle?.isLiveOrOngoing == true) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(SunsetRed)
                    .border(1.5.dp, Color.White, CircleShape)
            )
        } else if (isTerminal) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(11.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline)
                    .border(1.5.dp, Color.White, CircleShape)
            )
        }
    }
}

@Composable
private fun ActivityMapPin(
    category: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .size(38.dp)
                .shadow(5.dp, CircleShape),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(2.5.dp, SunsetMagenta)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = categoryIcon(category),
                    contentDescription = "Find company $category marker",
                    tint = SunsetMagenta,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(3.dp)
                .size(14.dp)
                .clip(CircleShape)
                .background(SunsetMagenta)
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Group,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(9.dp)
            )
        }
    }
}

@Composable
private fun PersonMapPin(
    initials: String,
    photoUrl: String?,
    accentColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .shadow(5.dp, CircleShape)
                .border(2.5.dp, Color.White, CircleShape)
                .clip(CircleShape)
        ) {
            SaathAvatar(
                initials = initials,
                photoUrl = photoUrl,
                size = 40.dp,
                accentColor = accentColor,
                showOnlineDot = true
            )
        }
    }
}

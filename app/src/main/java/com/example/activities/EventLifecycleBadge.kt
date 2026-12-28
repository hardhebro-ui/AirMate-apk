package com.example.activities

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Upcoming
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.EventLifecycleInfo
import com.example.domain.EventLifecycleState
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SunsetCoral
import com.example.ui.theme.SunsetGold
import com.example.ui.theme.SunsetIndigo
import com.example.ui.theme.SunsetIndigoLight
import com.example.ui.theme.SunsetOrange
import com.example.ui.theme.SunsetRed
import com.example.ui.theme.SunsetYellow

@Composable
fun EventLifecycleBadge(
    lifecycle: EventLifecycleInfo,
    modifier: Modifier = Modifier,
    useOverlayStyle: Boolean = false
) {
    val extended = LocalSaathColors.current
    val isDark = extended.isDark

    val containerColor: Color
    val contentColor: Color
    val borderColor: Color?

    if (useOverlayStyle) {
        when (lifecycle.state) {
            EventLifecycleState.LIVE -> {
                containerColor = Color(0xFFD91B1B)
                contentColor = Color.White
                borderColor = Color.White.copy(alpha = 0.65f)
            }
            EventLifecycleState.ONGOING -> {
                containerColor = Color(0xFFC2410C)
                contentColor = Color.White
                borderColor = Color.White.copy(alpha = 0.45f)
            }
            EventLifecycleState.STARTING_SOON -> {
                containerColor = Color(0xFF1A1612).copy(alpha = 0.86f)
                contentColor = SunsetYellow
                borderColor = SunsetGold.copy(alpha = 0.7f)
            }
            EventLifecycleState.COMING_SOON -> {
                containerColor = Color(0xFF161626).copy(alpha = 0.86f)
                contentColor = Color.White
                borderColor = SunsetIndigoLight.copy(alpha = 0.65f)
            }
            EventLifecycleState.FULL -> {
                containerColor = Color(0xFF2B1410).copy(alpha = 0.88f)
                contentColor = Color(0xFFFFC1B3)
                borderColor = SunsetCoral.copy(alpha = 0.7f)
            }
            EventLifecycleState.CANCELLED -> {
                containerColor = MaterialTheme.colorScheme.error
                contentColor = Color.White
                borderColor = null
            }
            EventLifecycleState.ENDED, EventLifecycleState.CLOSED -> {
                containerColor = Color(0xFF16161A).copy(alpha = 0.84f)
                contentColor = Color(0xFFD8D8DF)
                borderColor = Color.White.copy(alpha = 0.25f)
            }
        }
    } else {
        when (lifecycle.state) {
            EventLifecycleState.LIVE -> {
                containerColor = if (isDark) Color(0xFF471214) else Color(0xFFFEE2E2)
                contentColor = if (isDark) Color(0xFFFF9B9B) else Color(0xFFB91C1C)
                borderColor = SunsetRed.copy(alpha = if (isDark) 0.55f else 0.35f)
            }
            EventLifecycleState.ONGOING -> {
                containerColor = if (isDark) Color(0xFF3E1F10) else Color(0xFFFFEDD5)
                contentColor = if (isDark) SunsetYellow else Color(0xFF9A3412)
                borderColor = SunsetOrange.copy(alpha = if (isDark) 0.5f else 0.35f)
            }
            EventLifecycleState.STARTING_SOON -> {
                containerColor = if (isDark) Color(0xFF3A2B0E) else Color(0xFFFEF3C7)
                contentColor = if (isDark) SunsetYellow else Color(0xFF854D0E)
                borderColor = SunsetGold.copy(alpha = if (isDark) 0.55f else 0.45f)
            }
            EventLifecycleState.COMING_SOON -> {
                containerColor = if (isDark) Color(0xFF232040) else Color(0xFFECEBFF)
                contentColor = if (isDark) SunsetIndigoLight else Color(0xFF3730A3)
                borderColor = SunsetIndigo.copy(alpha = if (isDark) 0.45f else 0.25f)
            }
            EventLifecycleState.FULL -> {
                containerColor = if (isDark) Color(0xFF3D1A14) else Color(0xFFFFE6E0)
                contentColor = if (isDark) Color(0xFFFFB09D) else Color(0xFF9A2C16)
                borderColor = SunsetCoral.copy(alpha = if (isDark) 0.45f else 0.3f)
            }
            EventLifecycleState.CANCELLED -> {
                containerColor = MaterialTheme.colorScheme.errorContainer
                contentColor = MaterialTheme.colorScheme.onErrorContainer
                borderColor = null
            }
            EventLifecycleState.ENDED, EventLifecycleState.CLOSED -> {
                containerColor = MaterialTheme.colorScheme.surfaceVariant
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                borderColor = null
            }
        }
    }

    val pulseAlpha = if (lifecycle.state == EventLifecycleState.LIVE) {
        val transition = rememberInfiniteTransition(label = "live_badge_pulse")
        val anim by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750),
                repeatMode = RepeatMode.Reverse
            ),
            label = "live_dot_alpha"
        )
        anim
    } else {
        1f
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when (lifecycle.state) {
                EventLifecycleState.LIVE -> Box(
                    modifier = Modifier
                        .size(7.dp)
                        .alpha(pulseAlpha)
                        .clip(CircleShape)
                        .background(if (useOverlayStyle) Color.White else SunsetRed)
                )
                EventLifecycleState.ONGOING -> Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (useOverlayStyle) Color.White else SunsetOrange)
                )
                EventLifecycleState.STARTING_SOON -> Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
                EventLifecycleState.COMING_SOON -> Icon(
                    imageVector = Icons.Rounded.Upcoming,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
                EventLifecycleState.FULL -> Icon(
                    imageVector = Icons.Rounded.Group,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
                EventLifecycleState.ENDED -> Icon(
                    imageVector = Icons.Rounded.TaskAlt,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
                EventLifecycleState.CLOSED -> Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
                EventLifecycleState.CANCELLED -> Icon(
                    imageVector = Icons.Rounded.Cancel,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = lifecycle.badgeText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

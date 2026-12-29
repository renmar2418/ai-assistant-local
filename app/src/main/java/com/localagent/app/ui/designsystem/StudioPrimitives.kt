package com.localagent.app.ui.designsystem

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Shared Editorial Minimalist Studio UI Primitives (`ui/designsystem/`).
 * Keeps Cards, Badges, Section Headers, Pulsing Live Dots, and Sheet Headers
 * visually consistent across Chat, Models, Lab, Files, Terminal, and Browser.
 */
@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = LocalAgentColors.hairline,
    cornerRadius: Dp = StudioRadii.card,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(cornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .border(StudioBorders.hairline, borderColor, RoundedCornerShape(cornerRadius))
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
fun StudioSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.9.sp,
            color = cs.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun StudioBadge(
    label: String,
    color: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    leadingDot: Boolean = false,
    pulsing: Boolean = false
) {
    Surface(
        color = color.copy(alpha = 0.13f),
        shape = RoundedCornerShape(StudioRadii.pill),
        modifier = modifier.border(StudioBorders.hairline, color.copy(alpha = 0.25f), RoundedCornerShape(StudioRadii.pill))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingDot) {
                if (pulsing) StudioPulsingDot(color = color, size = 6.dp)
                else Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            }
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StudioPulsingDot(
    color: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "studio_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.30f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = StudioMotion.PULSE_MS),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )
    Box(
        modifier = modifier
            .size(size)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun StudioSheetHeader(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    closeButtonTestTag: String? = null
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .padding(top = 10.dp, bottom = 6.dp)
                .width(34.dp)
                .height(3.5.dp)
                .clip(RoundedCornerShape(StudioRadii.pill))
                .background(ext.hairline)
                .align(Alignment.CenterHorizontally)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Surface(
                    color = cs.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(32.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = cs.onPrimaryContainer, modifier = Modifier.size(17.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 11.5.sp,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Surface(
                color = cs.surfaceVariant,
                shape = CircleShape,
                modifier = Modifier
                    .size(32.dp)
                    .then(
                        if (!closeButtonTestTag.isNullOrBlank()) Modifier.testTag(closeButtonTestTag)
                        else Modifier
                    )
                    .clickable { onDismiss() }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, contentDescription = "Close overlay", tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
        }
        HorizontalDivider(thickness = StudioBorders.hairline, color = ext.hairline)
    }
}

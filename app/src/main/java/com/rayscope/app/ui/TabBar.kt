package com.rayscope.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rayscope.fluid.LiveIcon
import com.rayscope.fluid.fluidSpan
import com.rayscope.fluid.playOnRise
import kotlin.math.min

/**
 * Bottom navigation: a capsule floating over the content. Equal tabs, each an icon with its label under it,
 * and one highlight that slides between them, stretching toward the tab it moves to and catching up.
 * Labels follow the "Подписи вкладок" setting; without them the bar is as low as the old one.
 * [dot] puts a status dot on the icon of tab [dotIndex].
 */
@Composable
fun TabBar(
    items: List<Pair<ImageVector, String>>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    dotIndex: Int = -1,
    dot: Boolean = false,
) {
    val c = ray
    val ui = LocalUi.current
    val shape = c.pill
    val span = fluidSpan(selected.toFloat(), selected + 1f, ui.motion)
    BoxWithConstraints(
        modifier.fillMaxWidth().height(if (ui.tabLabels) 58.dp else 52.dp)
            .clip(shape).background(if (c.dark) Color(0xFF1C1D21) else Color.White).border(1.dp, c.stroke, shape)
            .padding(4.dp)
    ) {
        val w = maxWidth / items.size
        Box(
            Modifier.offset(x = w * span.start.value).width((w * (span.end.value - span.start.value)).coerceAtLeast(0.dp)).fillMaxHeight()
                .clip(shape).background(c.accent.copy(alpha = if (c.dark) 0.14f else 0.09f))
        )
        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { i, item ->
                TabCell(
                    item.first, item.second, selected = i == selected, labels = ui.tabLabels, dot = dot && i == dotIndex,
                    motion = ui.motion, modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onSelect(i) }
            }
        }
    }
}

@Composable
private fun TabCell(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    labels: Boolean,
    dot: Boolean,
    motion: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = ray
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val ink by animateColorAsState(if (selected) c.accent else c.hint, tween(180), label = "tabInk")
    val k by animateFloatAsState(if (pressed) 0.9f else 1f, tween(if (pressed) 90 else 220, easing = PressOut), label = "tabPress")
    // the icon plays its motion when its tab gets picked, by a tap or from another screen
    val picked = playOnRise(selected)
    Column(
        modifier.selectable(selected = selected, interactionSource = src, indication = null, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.graphicsLayer {
                scaleX = k
                scaleY = k
            }
        ) {
            LiveIcon(
                icon, if (selected) c.accent else c.hint, Modifier.size(22.dp),
                contentDescription = if (labels) null else label, play = picked, motion = motion
            )
            if (dot) {
                Box(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp).size(7.dp).clip(CircleShape).background(Good))
            }
        }
        if (labels) {
            // the bar has a fixed height, so the label stops growing at 130 % text size
            val d = LocalDensity.current
            val f = min(d.fontScale, 1.3f) / d.fontScale
            Spacer(Modifier.height(2.dp))
            Text(
                label, color = ink, fontSize = 11.sp * f, lineHeight = 14.sp * f, letterSpacing = 0.2.sp * f,
                fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false
            )
        }
    }
}

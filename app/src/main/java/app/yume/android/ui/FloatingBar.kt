package app.yume.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.yume.android.Prefs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity

/** Высота плавающей панели вкладок без внешних отступов. */
val FloatingBarHeight: Dp = 68.dp

/**
 * Плавающая панель-капсула в стиле One UI: одна «таблетка», активная вкладка подсвечена своей таблеткой.
 * [glass] — полупрозрачный фон (под ним может быть размытие, его вешает вызывающий через [modifier]).
 */
@Composable
fun FloatingTabBar(
    titles: List<String>,
    icons: List<ImageVector>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    glass: Boolean = false,
    wide: Boolean = false,
    compact: Boolean = false,
) {
    val view = LocalView.current
    val scheme = MaterialTheme.colorScheme
    val container = scheme.surface.copy(alpha = if (glass) .78f else 1f)
    val showActiveLabel = compact && LocalDensity.current.fontScale <= 1.4f
    val motion = androidx.compose.animation.core.tween<Color>(if (Prefs.reduceMotion) 0 else 170)
    @Composable fun Destination(i: Int, modifier: Modifier) {
        val active = i == selected
        val pill by animateColorAsState(if (active) scheme.primaryContainer else Color.Transparent, motion, label = "pill")
        val ink by animateColorAsState(if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant, motion, label = "ink")
        Column(
            modifier.height(56.dp).clip(CircleShape).background(pill)
                .semantics { contentDescription = titles[i] }
                .selectable(selected = active, role = Role.Tab) {
                    if (!active) {
                        Haptics.tap(view)
                        onSelect(i)
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icons[i], null, Modifier.size(if (compact) 26.dp else 22.dp), tint = ink)
            if (!compact || (showActiveLabel && active)) Text(
                titles[i], color = ink, maxLines = 1, softWrap = false,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.sp),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
    Surface(
        modifier = if (wide) modifier else modifier.widthIn(max = 540.dp).fillMaxWidth().height(FloatingBarHeight),
        shape = RoundedCornerShape(34.dp), color = container, shadowElevation = 3.dp,
    ) {
        if (wide) Column(Modifier.padding(6.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            titles.indices.forEach { Destination(it, Modifier.fillMaxWidth()) }
        } else Row(Modifier.padding(6.dp).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            titles.indices.forEach { Destination(it, Modifier.weight(if (showActiveLabel && it == selected) 2f else 1f)) }
        }
    }
}

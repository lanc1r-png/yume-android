package app.yume.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yume.android.Nav
import app.yume.android.Prefs
import app.yume.android.Route
import app.yume.android.data.OfflineStore
import app.yume.android.data.Site

/** Consume upward motion before the list, expand only when it reaches the top. */
@Composable
fun OneScreen(
    title: String,
    compact: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    val progress = rememberSaveable { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val extra = if (maxHeight < 420.dp || compact) 0.dp else minOf(104.dp, maxHeight * .15f)
        val range = with(LocalDensity.current) { extra.toPx() }
        val nested = remember(range) {
            object : NestedScrollConnection {
                private fun move(delta: Float): Offset {
                    if (range == 0f) return Offset.Zero
                    val before = progress.floatValue
                    val after = (before - delta / range).coerceIn(0f, 1f)
                    progress.floatValue = after
                    return Offset(0f, (before - after) * range)
                }

                override fun onPreScroll(available: Offset, source: NestedScrollSource) =
                    if (available.y < 0f) move(available.y) else Offset.Zero

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                    if (available.y > 0f) move(available.y) else Offset.Zero
            }
        }
        val open = if (range == 0f) 0f else 1f - progress.floatValue
        Column(Modifier.fillMaxSize().nestedScroll(nested)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp + extra * open).padding(start = 20.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title, Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                    fontSize = (22f + 13f * open).sp,
                    lineHeight = (28f + 15f * open).sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                actions()
            }
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
        }
    }
}

@Composable
fun OneGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

@Composable
fun OneRow(
    title: String, icon: ImageVector, subtitle: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun DownloadsRow() {
    val count = OfflineStore.totalChapters()
    OneRow("Скачанные", Icons.Filled.KeyboardArrowDown,
        if (count > 0) "Глав на устройстве · $count  •  ${OfflineStore.sizeText()}" else "Чтение без интернета",
    ) { Nav.push(Route.Offline()) }
}

@Composable
fun PlatformDock() {
    val view = LocalView.current
    val current = Site.current
    val sources = Site.entries.filter { it.key in Prefs.ACTIVE_PLATFORMS }
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surface)
            .padding(4.dp).selectableGroup(),
    ) {
        val columns = if (maxWidth.value / LocalDensity.current.fontScale < 340) 2 else 4
        Column {
            sources.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth()) {
                    group.forEach { site ->
                        val active = site == current
                        val scheme = MaterialTheme.colorScheme
                        Box(
                            Modifier.weight(1f).clip(CircleShape)
                                .background(if (active) scheme.primaryContainer else scheme.surface)
                                .selectable(active, role = Role.Tab) {
                                    if (!active) {
                                        Haptics.tap(view)
                                        Prefs.selectPlatform(site.key)
                                    }
                                }.heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(site.title, style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

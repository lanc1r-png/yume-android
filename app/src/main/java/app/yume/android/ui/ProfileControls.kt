@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.yume.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.yume.android.Nav
import app.yume.android.Route
import app.yume.android.data.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun ProfileControls() {
    var sheet by remember { mutableStateOf(false) }
    if (ProfilePrivacy.state.show(Section.ACTIVITY)) {
        FilledTonalButton({ Nav.push(Route.Stats()) }, Modifier.fillMaxWidth()) { Text("Моя активность") }
    }
    OutlinedButton({ sheet = true }, Modifier.fillMaxWidth()) { Text("Приватность") }
    if (sheet) PrivacySheet { sheet = false }
}

@Composable
internal fun PrivacySheet(close: () -> Unit) {
    val session = remember { Sessions.current }
    val policy = ProfilePrivacy.state
    var reveal by remember { mutableStateOf(false) }
    val hidden = policy.hidden.filterKeys { it.startsWith(session.site.key + ".") }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(contentPadding = PaddingValues(18.dp, 0.dp, 18.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text("Приватность", style = MaterialTheme.typography.headlineSmall)
                Text("Что показывать в профиле этого аккаунта на устройстве", style = MaterialTheme.typography.bodyMedium)
            }
            items(Section.entries.toList()) { section ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(section.label, Modifier.weight(1f))
                    Switch(policy.show(section), { ProfilePrivacy.set(session, section, it) },
                        Modifier.semantics { contentDescription = section.label })
                }
            }
            item {
                Text("Скрывайте тайтлы в их карточках. Скрытые тайтлы и приватный источник исключены из внешних копий. Полная копия остаётся на устройстве.",
                    style = MaterialTheme.typography.bodySmall)
                if (hidden.isNotEmpty()) TextButton({ reveal = !reveal }) {
                    Text(if (reveal) "Свернуть" else "Показать скрытые на этом источнике (${hidden.size})")
                }
            }
            if (reveal) items(hidden.keys.toList()) { key ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(hidden.getValue(key), Modifier.weight(1f))
                    TextButton({ ProfilePrivacy.restore(session, key) }) { Text("Вернуть") }
                }
            }
            item { Button(close, Modifier.fillMaxWidth()) { Text("Готово") } }
        }
    }
}

@Composable
internal fun TitlePrivacy(title: Title) {
    val session = remember { Sessions.current }
    val key = session.site.key + "." + title.id
    val hidden = key in ProfilePrivacy.state.hidden
    TextButton({
        if (hidden) ProfilePrivacy.restore(session,key) else {
            ProfilePrivacy.hide(session,title)
            CatalogModel.query = ""
        }
    }) { Text(if (hidden) "Вернуть тайтл" else "Скрыть тайтл") }
}

@Composable
fun StatsScreen(onClose: () -> Unit) {
    val today = LocalDate.now()
    val days = ActivityStore.days()
    var selected by remember { mutableStateOf(today) }
    val month = YearMonth.from(selected)
    val active = days[selected.toString()]
    val label = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.forLanguageTag("ru"))
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        OneHeader("Моя активность", onClose, subtitle = "Дней подряд · " + ActivityStore.streak(days,today))
        if (!ProfilePrivacy.state.show(Section.ACTIVITY)) return@Column
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ selected = month.minusMonths(1).atDay(1) },
                                Modifier.semantics { contentDescription = "Предыдущий месяц" }) { Text("‹") }
                            Text(month.format(label), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            TextButton({ selected = minOf(month.plusMonths(1).atDay(1),today) },
                                Modifier.semantics { contentDescription = "Следующий месяц" },
                                enabled = month < YearMonth.from(today)) { Text("›") }
                        }
                        Row { for (name in listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс"))
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(name) }
                        }
                        val first = month.atDay(1).dayOfWeek.value - 1
                        repeat((month.lengthOfMonth() + first + 6) / 7) { row ->
                            Row {
                                repeat(7) { column ->
                                    val n = row * 7 + column - first + 1
                                    if (n !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                                    else {
                                        val date = month.atDay(n)
                                        val count = days[date.toString()]?.total ?: 0
                                        val colors = MaterialTheme.colorScheme
                                        val bg = when {
                                            date == selected -> colors.primary
                                            count > 0 -> colors.secondaryContainer
                                            else -> colors.surfaceContainer
                                        }
                                        Box(Modifier.weight(1f).heightIn(min = 46.dp).padding(2.dp)
                                            .clip(RoundedCornerShape(14.dp)).background(bg)
                                            .clickable(enabled = date <= today) { selected = date }
                                            .semantics { contentDescription = "$date · $count" },
                                            contentAlignment = Alignment.Center) {
                                            Text(n.toString(), color = when {
                                                date == selected -> colors.onPrimary
                                                date > today -> colors.onSurface.copy(alpha = 0.38f)
                                                count > 0 -> colors.onSecondaryContainer
                                                else -> colors.onSurface
                                            })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Text(selected.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) + " · " +
                (active?.total ?: 0), style = MaterialTheme.typography.titleMedium) }
            items(active?.parts.orEmpty()) { Text(it) }
            item {
                Text("Дней чтения · " + days.values.count { it.manga + it.novels > 0 },
                    style = MaterialTheme.typography.titleLarge)
                AuthStore.user?.streak?.let { Text("Дней подряд на сайте · $it") }
            }
            for (period in listOf(7,30,0)) item {
                val values = if (period == 0) days.values else (0 until period).mapNotNull { days[today.minusDays(it.toLong()).toString()] }
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(if (period == 0) "За сохранённое время" else "За $period дней", style = MaterialTheme.typography.titleMedium)
                        Text("Серий · ${values.sumOf { it.episodes }}   Манга · ${values.sumOf { it.manga }}   Ранобэ · ${values.sumOf { it.novels }}")
                    }
                }
            }
            item { Text("Одна часть учитывается раз в местный день. Манга — после завершения главы, ранобэ — при открытии текста, аниме — при запуске в плеере приложения. Старые записи о сериях отражают открытия. Приватные и скрытые тайтлы исключены.",
                style = MaterialTheme.typography.bodySmall) }
        }
    }
}

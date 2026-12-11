package com.optic.schedulewidget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.optic.schedulewidget.data.BellStatus
import com.optic.schedulewidget.data.ClassOption
import com.optic.schedulewidget.data.LessonItem
import com.optic.schedulewidget.data.ScheduleParser
import com.optic.schedulewidget.data.SchedulePayload
import com.optic.schedulewidget.data.ScheduleRepository
import com.optic.schedulewidget.data.ScheduleSyncWorker
import com.optic.schedulewidget.widget.ScheduleWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScheduleSyncWorker.ensureScheduled(this)
        val repo = ScheduleRepository(this)

        setContent {
            MaterialTheme {
                ScheduleScreen(
                    repo = repo,
                    onScheduleUpdated = { ScheduleWidgetProvider.updateAllWidgets(this) }
                )
            }
        }
    }
}

private val DAY_LABELS = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScheduleScreen(
    repo: ScheduleRepository,
    onScheduleUpdated: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var payload by remember { mutableStateOf(repo.getCachedSchedule()) }
    var classes by remember { mutableStateOf<List<ClassOption>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showClassPicker by remember { mutableStateOf(false) }
    var apiUrlInput by remember { mutableStateOf(repo.getApiBaseUrl()) }
    var groupInput by remember { mutableStateOf(repo.getGroup()) }
    var selectedTab by remember { mutableIntStateOf(0) }

    fun refresh() {
        scope.launch {
            isLoading = true
            statusMessage = null
            val res = withContext(Dispatchers.IO) { repo.fetchAndCacheSchedule() }
            res.onSuccess {
                payload = it
                groupInput = it.group
                onScheduleUpdated()
                statusMessage = "Обновлено (${it.sourceStatus})"
            }.onFailure {
                statusMessage = "Ошибка: ${it.message}"
            }
            val clsRes = withContext(Dispatchers.IO) { repo.fetchClasses() }
            clsRes.onSuccess { classes = it }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    if (showClassPicker) {
        AlertDialog(
            onDismissRequest = { showClassPicker = false },
            title = { Text("Выбор класса") },
            text = {
                if (classes.isEmpty()) {
                    Text("Список классов ещё не загружен. Проверьте URL сервера.")
                } else {
                    LazyColumn(modifier = Modifier.height(320.dp)) {
                        item {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                classes.forEach { option ->
                                    FilterChip(
                                        selected = option.name.equals(groupInput, ignoreCase = true),
                                        onClick = {
                                            groupInput = option.name
                                            repo.setGroup(option.name)
                                            showClassPicker = false
                                            refresh()
                                        },
                                        label = { Text(option.name) }
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showClassPicker = false }) {
                    Text("Закрыть")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val activeGroup = payload?.group ?: groupInput
                    Text("Расписание · $activeGroup")
                },
                actions = {
                    OutlinedButton(onClick = { showClassPicker = true }) {
                        Text("Класс")
                    }
                    OutlinedButton(
                        onClick = { showSettings = !showSettings },
                        modifier = Modifier.padding(start = 6.dp)
                    ) {
                        Text(if (showSettings) "Закрыть" else "Сервер")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (showSettings) {
                OutlinedTextField(
                    value = apiUrlInput,
                    onValueChange = { apiUrlInput = it },
                    label = { Text("URL сервера в Германии") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = groupInput,
                    onValueChange = { groupInput = it },
                    label = { Text("Класс / группа (напр. 9а)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        repo.setApiBaseUrl(apiUrlInput)
                        repo.setGroup(groupInput)
                        showSettings = false
                        refresh()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Сохранить и обновить")
                }
                Spacer(Modifier.height(12.dp))
            }

            payload?.let { current ->
                StatusBanner(current)
                Spacer(Modifier.height(12.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Button(onClick = { refresh() }, enabled = !isLoading) {
                    Text(if (isLoading) "Загрузка..." else "Обновить")
                }
                statusMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            val upcoming = payload?.upcomingDays.orEmpty()
            val tabLabels = if (upcoming.isNotEmpty()) {
                upcoming.mapIndexed { idx, day ->
                    val prefix = when (idx) {
                        0 -> "Сегодня"
                        1 -> "Завтра"
                        else -> day.weekdayShort
                    }
                    val mark = if (day.hasChanges) " *" else ""
                    "$prefix ${day.displayDate}$mark"
                }
            } else {
                DAY_LABELS
            }

            val safeTab = selectedTab.coerceIn(0, (tabLabels.size - 1).coerceAtLeast(0))
            ScrollableTabRow(selectedTabIndex = safeTab) {
                tabLabels.forEachIndexed { idx, label ->
                    Tab(
                        selected = safeTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(label) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            val dayLessons = if (upcoming.isNotEmpty()) {
                upcoming.getOrNull(safeTab)?.lessons.orEmpty()
            } else {
                val fallbackDay = (LocalDate.now().dayOfWeek.value - 1 + safeTab) % 7 + 1
                payload?.days?.get(fallbackDay).orEmpty()
            }

            if (dayLessons.isEmpty()) {
                Text(
                    text = "Нет уроков на выбранный день",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 16.dp)
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(dayLessons) { lesson ->
                        LessonCard(lesson)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(payload: SchedulePayload) {
    val status = remember(payload) { ScheduleParser.computeStatus(payload) }
    val (title, subtitle) = when (status) {
        is BellStatus.InLesson ->
            "Сейчас: ${status.lesson.subject}" to "До звонка ${status.minutesLeft} мин (${status.lesson.start}–${status.lesson.end})"
        is BellStatus.InBreak ->
            "Перемена" to "До «${status.nextLesson.subject}» ${status.minutesToNext} мин"
        is BellStatus.BeforeSchool ->
            "До начала занятий ${status.minutesToFirst} мин" to "Первый урок: ${status.firstLesson.subject}"
        BellStatus.AfterSchool ->
            "Уроки закончились" to "На сегодня всё"
        BellStatus.NoLessonsToday ->
            "Сегодня выходной" to "Уроков нет"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LessonCard(lesson: LessonItem) {
    val containerColor = when {
        lesson.isCanceled -> MaterialTheme.colorScheme.errorContainer
        lesson.isChanged -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val badge = when {
                    lesson.isCanceled -> " (отменён)"
                    lesson.isChanged -> " (замена)"
                    else -> ""
                }
                Text(
                    text = "${lesson.index}. ${lesson.subject}$badge",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (lesson.isCanceled) TextDecoration.LineThrough else TextDecoration.None
                )
                val details = listOfNotNull(
                    lesson.teacher.takeIf { it.isNotBlank() },
                    lesson.room.takeIf { it.isNotBlank() }?.let { "каб. $it" }
                ).joinToString(" • ")
                if (details.isNotBlank()) {
                    Text(details, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                text = "${lesson.start}–${lesson.end}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

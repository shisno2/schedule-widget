package com.optic.schedulewidget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            var themeMode by remember { mutableStateOf(repo.getThemeMode()) }
            val useDark = when (themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            MaterialTheme(
                colorScheme = if (useDark) darkColorScheme() else lightColorScheme()
            ) {
                ScheduleScreen(
                    repo = repo,
                    themeMode = themeMode,
                    onThemeChange = {
                        themeMode = it
                        repo.setThemeMode(it)
                    },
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
    themeMode: String,
    onThemeChange: (String) -> Unit,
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
    var showRoom by remember { mutableStateOf(repo.getShowRoom()) }
    var showTeacher by remember { mutableStateOf(repo.getShowTeacher()) }
    var widgetDemoMode by remember { mutableStateOf(repo.getWidgetDemoMode()) }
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

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Настройки") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Виджет (превью)", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    WidgetPreviewCard()
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Демо-урок на виджете", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = widgetDemoMode,
                            onCheckedChange = {
                                widgetDemoMode = it
                                repo.setWidgetDemoMode(it)
                                onScheduleUpdated()
                            }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("Тема оформления", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("system" to "Авто", "dark" to "Тёмная", "light" to "Светлая").forEach { (key, label) ->
                            FilterChip(
                                selected = themeMode == key,
                                onClick = { onThemeChange(key) },
                                label = { Text(label) }
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Показывать кабинет")
                        Switch(
                            checked = showRoom,
                            onCheckedChange = {
                                showRoom = it
                                repo.setShowRoom(it)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Показывать учителя")
                        Switch(
                            checked = showTeacher,
                            onCheckedChange = {
                                showTeacher = it
                                repo.setShowTeacher(it)
                            }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = apiUrlInput,
                        onValueChange = { apiUrlInput = it },
                        label = { Text("URL сервера") },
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

                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("О приложении", style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Версия: ${BuildConfig.VERSION_NAME} (код ${BuildConfig.VERSION_CODE})\n" +
                            "Разработчик: Kai Workshop • OPTIC\n" +
                            "Источник: raspisanie.nikasoft.ru\n" +
                            "Синхронизация: каждые 15 мин",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repo.setApiBaseUrl(apiUrlInput)
                        repo.setGroup(groupInput)
                        showSettings = false
                        refresh()
                    }
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSettings = false }) {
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.DateRange,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Расписание · $activeGroup")
                    }
                },
                actions = {
                    OutlinedButton(onClick = { showClassPicker = true }) {
                        Text("Класс")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Настройки")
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
            payload?.let { current ->
                StatusBanner(current)
                Spacer(Modifier.height(12.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = { refresh() }, enabled = !isLoading) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isLoading) "Загрузка..." else "Обновить")
                }
                statusMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall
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
                        LessonCard(lesson, showRoom = showRoom, showTeacher = showTeacher)
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPreviewCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("УРОК 3", color = Color(0xFF8AB4F8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("до звонка 18 мин", color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(4.dp))
            Text("Информатика", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("10:15–10:55 • каб. 108", color = Color(0xFF9CA3AF), fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Text("Далее: Физика (11:10)", color = Color(0xFFD1D5DB), fontSize = 12.sp)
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
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Notifications,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun LessonCard(
    lesson: LessonItem,
    showRoom: Boolean,
    showTeacher: Boolean
) {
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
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
                    lesson.teacher.takeIf { showTeacher && it.isNotBlank() },
                    lesson.room.takeIf { showRoom && it.isNotBlank() }?.let { "каб. $it" }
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

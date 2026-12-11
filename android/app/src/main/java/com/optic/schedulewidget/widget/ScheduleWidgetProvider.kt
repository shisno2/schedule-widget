package com.optic.schedulewidget.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.optic.schedulewidget.MainActivity
import com.optic.schedulewidget.R
import com.optic.schedulewidget.data.BellStatus
import com.optic.schedulewidget.data.ScheduleParser
import com.optic.schedulewidget.data.ScheduleRepository
import com.optic.schedulewidget.data.ScheduleSyncWorker

class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        ScheduleSyncWorker.ensureScheduled(context)
        scheduleMinuteTick(context)
        for (widgetId in appWidgetIds) {
            renderWidget(context, appWidgetManager, widgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TICK_UPDATE) {
            updateAllWidgets(context)
            scheduleMinuteTick(context)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(tickPendingIntent(context))
    }

    companion object {
        const val ACTION_TICK_UPDATE = "com.optic.schedulewidget.ACTION_TICK_UPDATE"

        fun updateAllWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, ScheduleWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            for (id in ids) {
                renderWidget(context, manager, id)
            }
        }

        private fun renderWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_schedule)
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPending)

            val repo = ScheduleRepository(context)
            if (repo.getWidgetDemoMode()) {
                views.setTextViewText(R.id.widget_status_label, "УРОК 3 (ДЕМО)")
                views.setTextViewText(R.id.widget_countdown, "до звонка 18 мин")
                views.setTextViewText(R.id.widget_current_subject, "Информатика")
                views.setTextViewText(R.id.widget_current_meta, "10:15–10:55 • каб. 108")
                views.setTextViewText(R.id.widget_next_lesson, "Далее: Физика (11:10)")
                appWidgetManager.updateAppWidget(appWidgetId, views)
                return
            }

            val payload = repo.getCachedSchedule()
            if (payload == null) {
                views.setTextViewText(R.id.widget_status_label, "НЕТ ДАННЫХ")
                views.setTextViewText(R.id.widget_countdown, "нажмите")
                views.setTextViewText(R.id.widget_current_subject, "Откройте приложение")
                views.setTextViewText(R.id.widget_current_meta, "Для первой синхронизации")
                views.setTextViewText(R.id.widget_next_lesson, "Далее: —")
            } else {
                when (val status = ScheduleParser.computeStatus(payload)) {
                    is BellStatus.InLesson -> {
                        val lesson = status.lesson
                        views.setTextViewText(R.id.widget_status_label, "УРОК ${lesson.index}")
                        views.setTextViewText(R.id.widget_countdown, "до звонка ${status.minutesLeft} мин")
                        views.setTextViewText(R.id.widget_current_subject, lesson.subject)
                        val meta = listOfNotNull(
                            "${lesson.start}–${lesson.end}",
                            lesson.room.takeIf { it.isNotBlank() }?.let { "каб. $it" }
                        ).joinToString(" • ")
                        views.setTextViewText(R.id.widget_current_meta, meta)
                        val nextText = status.nextLesson?.let {
                            "Далее: ${it.subject} (${it.start})"
                        } ?: "Далее: последний урок"
                        views.setTextViewText(R.id.widget_next_lesson, nextText)
                    }
                    is BellStatus.InBreak -> {
                        val next = status.nextLesson
                        views.setTextViewText(R.id.widget_status_label, "ПЕРЕМЕНА")
                        views.setTextViewText(R.id.widget_countdown, "до урока ${status.minutesToNext} мин")
                        views.setTextViewText(R.id.widget_current_subject, "Следующий: ${next.subject}")
                        views.setTextViewText(
                            R.id.widget_current_meta,
                            "${next.start}–${next.end}" + if (next.room.isNotBlank()) " • каб. ${next.room}" else ""
                        )
                        views.setTextViewText(R.id.widget_next_lesson, "Урок ${next.index}")
                    }
                    is BellStatus.BeforeSchool -> {
                        val first = status.firstLesson
                        views.setTextViewText(R.id.widget_status_label, "СКОРО НАЧАЛО")
                        views.setTextViewText(R.id.widget_countdown, "через ${status.minutesToFirst} мин")
                        views.setTextViewText(R.id.widget_current_subject, first.subject)
                        views.setTextViewText(R.id.widget_current_meta, "${first.start}–${first.end}")
                        views.setTextViewText(R.id.widget_next_lesson, "Первый урок")
                    }
                    BellStatus.AfterSchool -> {
                        views.setTextViewText(R.id.widget_status_label, "ЗАВЕРШЕНО")
                        views.setTextViewText(R.id.widget_countdown, "отдых")
                        views.setTextViewText(R.id.widget_current_subject, "Уроки закончились")
                        views.setTextViewText(R.id.widget_current_meta, "Нажмите для полного расписания")
                        views.setTextViewText(R.id.widget_next_lesson, "Далее: завтра")
                    }
                    BellStatus.NoLessonsToday -> {
                        views.setTextViewText(R.id.widget_status_label, "ВЫХОДНОЙ")
                        views.setTextViewText(R.id.widget_countdown, "—")
                        views.setTextViewText(R.id.widget_current_subject, "Сегодня уроков нет")
                        views.setTextViewText(R.id.widget_current_meta, "Нажмите для расписания")
                        views.setTextViewText(R.id.widget_next_lesson, "")
                    }
                }
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun scheduleMinuteTick(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val triggerAt = System.currentTimeMillis() + 60_000L
            alarmManager.set(AlarmManager.RTC, triggerAt, tickPendingIntent(context))
        }

        private fun tickPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, ScheduleWidgetProvider::class.java).apply {
                action = ACTION_TICK_UPDATE
            }
            return PendingIntent.getBroadcast(
                context,
                1001,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}

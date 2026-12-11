package com.optic.schedulewidget.data

import android.content.Context
import com.optic.schedulewidget.BuildConfig
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ClassOption(val id: String, val name: String)

class ScheduleRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getApiBaseUrl(): String =
        prefs.getString(KEY_API_URL, BuildConfig.DEFAULT_API_BASE_URL)
            ?.trimEnd('/')
            .orEmpty()
            .ifBlank { BuildConfig.DEFAULT_API_BASE_URL }

    fun setApiBaseUrl(url: String) {
        prefs.edit().putString(KEY_API_URL, url.trim().trimEnd('/')).apply()
    }

    fun getGroup(): String =
        prefs.getString(KEY_GROUP, "default")?.ifBlank { "default" } ?: "default"

    fun setGroup(group: String) {
        prefs.edit().putString(KEY_GROUP, group.trim().ifBlank { "default" }).apply()
    }

    fun getThemeMode(): String =
        prefs.getString(KEY_THEME_MODE, "system") ?: "system"

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun getShowRoom(): Boolean = prefs.getBoolean(KEY_SHOW_ROOM, true)

    fun setShowRoom(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ROOM, show).apply()
    }

    fun getShowTeacher(): Boolean = prefs.getBoolean(KEY_SHOW_TEACHER, true)

    fun setShowTeacher(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_TEACHER, show).apply()
    }

    fun getWidgetDemoMode(): Boolean = prefs.getBoolean(KEY_WIDGET_DEMO, false)

    fun setWidgetDemoMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIDGET_DEMO, enabled).apply()
    }

    fun getCachedSchedule(): SchedulePayload? {
        val raw = prefs.getString(KEY_CACHED_JSON, null) ?: return null
        return runCatching { ScheduleParser.fromJson(raw) }.getOrNull()
    }

    fun fetchClasses(): Result<List<ClassOption>> {
        return runCatching {
            val baseUrl = getApiBaseUrl()
            val endpoint = URL("$baseUrl/api/classes")
            val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code from $endpoint")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            List(arr.length()) { i ->
                val item = arr.getJSONObject(i)
                ClassOption(
                    id = item.optString("id", ""),
                    name = item.optString("name", "")
                )
            }
        }
    }

    fun fetchAndCacheSchedule(): Result<SchedulePayload> {
        return runCatching {
            val baseUrl = getApiBaseUrl()
            val group = URLEncoder.encode(getGroup(), "UTF-8")
            val endpoint = URL("$baseUrl/api/schedule?group=$group")
            val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code from $endpoint")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val parsed = ScheduleParser.fromJson(body)
            prefs.edit().putString(KEY_CACHED_JSON, body).apply()
            parsed
        }
    }

    companion object {
        private const val PREFS_NAME = "schedule_widget_prefs"
        private const val KEY_API_URL = "api_base_url"
        private const val KEY_GROUP = "schedule_group"
        private const val KEY_CACHED_JSON = "cached_schedule_json"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_SHOW_ROOM = "show_room"
        private const val KEY_SHOW_TEACHER = "show_teacher"
        private const val KEY_WIDGET_DEMO = "widget_demo_mode"
    }
}

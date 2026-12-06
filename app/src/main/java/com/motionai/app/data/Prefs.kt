package com.motionai.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("motion_prefs")

class Prefs(private val ctx: Context) {
    private val kModel = stringPreferencesKey("model")
    private val kTheme = stringPreferencesKey("theme")
    private val kLang = stringPreferencesKey("lang")
    private val kFrames = booleanPreferencesKey("send_frames")

    val model: Flow<String> = ctx.store.data.map { it[kModel] ?: "auto" }
    val theme: Flow<String> = ctx.store.data.map { it[kTheme] ?: "system" }
    val language: Flow<String> = ctx.store.data.map { it[kLang] ?: "en" }
    val sendFrames: Flow<Boolean> = ctx.store.data.map { it[kFrames] ?: true }

    suspend fun setModel(v: String) = ctx.store.edit { it[kModel] = v }
    suspend fun setTheme(v: String) = ctx.store.edit { it[kTheme] = v }
    suspend fun setLanguage(v: String) = ctx.store.edit { it[kLang] = v }
    suspend fun setSendFrames(v: Boolean) = ctx.store.edit { it[kFrames] = v }
}

val LANGUAGES = listOf(
    "en" to "English", "tr" to "Türkçe", "az" to "Azərbaycanca", "ru" to "Русский", "es" to "Español",
    "de" to "Deutsch", "fr" to "Français", "ar" to "العربية",
)

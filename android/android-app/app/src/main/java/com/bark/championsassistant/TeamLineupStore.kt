package com.bark.championsassistant

import android.content.Context

/** 6 只阵容的本地存储，只存 showdownId。 */
internal class TeamLineupStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): List<String> =
        prefs.getString(KEY_LINEUP, null)
            ?.split(',')
            ?.filter { it.isNotBlank() }
            .orEmpty()

    fun save(ids: List<String>) {
        prefs.edit().putString(KEY_LINEUP, ids.joinToString(",")).apply()
    }

    private companion object {
        const val PREFS = "team_lineup"
        const val KEY_LINEUP = "lineup"
    }
}

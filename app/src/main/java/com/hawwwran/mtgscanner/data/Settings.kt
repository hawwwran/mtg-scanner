package com.hawwwran.mtgscanner.data

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the user set on the settings screen, kept in [prefs]. */
class Settings(private val prefs: SharedPreferences) {
    private val _money = MutableStateFlow(
        Money.entries.firstOrNull { it.code == prefs.getString(MONEY, null) } ?: Money.systemDefault(),
    )

    /** The currency prices show in; until picked, the system's (see [Money.systemDefault]). */
    val money: StateFlow<Money> = _money

    private val _beep = MutableStateFlow(prefs.getBoolean(BEEP, true))

    /** The scanner beeps when it adds a card. */
    val beep: StateFlow<Boolean> = _beep

    private val _vibrate = MutableStateFlow(prefs.getBoolean(VIBRATE, true))

    /** The scanner vibrates when it adds or corrects a card. */
    val vibrate: StateFlow<Boolean> = _vibrate

    fun setMoney(money: Money) {
        _money.value = money
        prefs.edit { putString(MONEY, money.code) }
    }

    fun setBeep(on: Boolean) {
        _beep.value = on
        prefs.edit { putBoolean(BEEP, on) }
    }

    fun setVibrate(on: Boolean) {
        _vibrate.value = on
        prefs.edit { putBoolean(VIBRATE, on) }
    }

    private companion object {
        const val MONEY = "currency"
        const val BEEP = "beep"
        const val VIBRATE = "vibrate"
    }
}

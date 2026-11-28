package app.sideping.service

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whether any SidePing screen is visible (set from the process lifecycle). */
@Singleton
class AppVisibility @Inject constructor() {
    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    fun set(visible: Boolean) {
        _foreground.value = visible
    }
}

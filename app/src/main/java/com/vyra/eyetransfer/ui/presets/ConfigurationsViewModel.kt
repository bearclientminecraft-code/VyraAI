package com.vyra.eyetransfer.ui.presets

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.presets.ConfigurationRepository
import com.vyra.eyetransfer.data.presets.FileConfigurationStore
import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.ConfigurationError
import com.vyra.eyetransfer.domain.presets.ConfigurationException
import com.vyra.eyetransfer.domain.presets.ConfigurationNaming
import com.vyra.eyetransfer.domain.presets.EditingParameters
import com.vyra.eyetransfer.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class ConfigurationsUiState(
    val isBusy: Boolean = true,
    val items: List<Configuration> = emptyList(),
    val activeId: String? = null,
    /**
     * The parameters being edited right now. No editor exists yet, so this only ever holds the
     * empty structure or the parameters of the loaded configuration. Future editors write here.
     */
    val current: EditingParameters = EditingParameters.empty(),
    val error: UiText? = null
) {
    val active: Configuration? get() = items.firstOrNull { it.id == activeId }

    /** True when the current parameters differ from the saved ones of the active configuration. */
    val hasUnsavedChanges: Boolean get() = active?.let { it.parameters != current } ?: false
}

object ConfigurationMessages {
    fun forThrowable(t: Throwable): UiText = UiText(
        when (t) {
            is ConfigurationException -> when (t.error) {
                ConfigurationError.NAME_EMPTY -> R.string.err_name_empty
                ConfigurationError.NAME_TOO_LONG -> R.string.err_name_too_long
                ConfigurationError.NAME_TAKEN -> R.string.err_name_taken
                ConfigurationError.NOT_FOUND -> R.string.err_config_not_found
            }
            is IOException -> R.string.err_config_storage
            else -> R.string.err_config_generic
        },
        if (t is ConfigurationException && t.error == ConfigurationError.NAME_TOO_LONG) {
            listOf(ConfigurationNaming.MAX_LENGTH)
        } else {
            emptyList()
        }
    )
}

/** Activity-scoped, so the active configuration and the current parameters survive tab switches. */
class ConfigurationsViewModel(
    app: Application,
    private val repository: ConfigurationRepository =
        ConfigurationRepository(FileConfigurationStore(File(app.filesDir, "configurations")))
) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(ConfigurationsUiState())
    val state: StateFlow<ConfigurationsUiState> = _state

    /** Main-thread flag: only one operation runs at a time (a second tap while busy is ignored). */
    private var running = false

    init {
        // Restore the previously active configuration, if any.
        execute { repository.active()?.parameters }
    }

    /** New configuration with an automatic name, saving the current parameters. [namePrefix] is localized by the UI. */
    fun createNew(namePrefix: String) {
        val current = _state.value.current
        execute { repository.create(namePrefix, current).parameters }
    }

    /** Loads a saved configuration: it becomes active and its parameters become the current ones. */
    fun select(id: String) {
        if (id == _state.value.activeId) return
        execute { repository.activate(id).parameters }
    }

    /** Overwrites the active configuration with the current parameters. */
    fun saveCurrentIntoActive() {
        val id = _state.value.activeId ?: return
        val current = _state.value.current
        execute { repository.updateParameters(id, current); null }
    }

    fun rename(id: String, name: String) = execute { repository.rename(id, name); null }

    fun delete(id: String) = execute { repository.delete(id); null }

    fun dismissError() = _state.update { it.copy(error = null) }

    /** Runs [operation] off the main thread; its result (if any) replaces the current parameters. */
    private fun execute(operation: () -> EditingParameters?) {
        if (running) return
        running = true
        _state.update { it.copy(isBusy = true, error = null) }
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val applied = operation()
                    Triple(repository.list(), repository.activeId(), applied)
                }
                _state.update {
                    it.copy(
                        isBusy = false,
                        items = outcome.first,
                        activeId = outcome.second,
                        current = outcome.third ?: it.current
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(isBusy = false, error = ConfigurationMessages.forThrowable(t)) }
            } finally {
                running = false
            }
        }
    }
}

class ConfigurationsViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = ConfigurationsViewModel(app) as T
}

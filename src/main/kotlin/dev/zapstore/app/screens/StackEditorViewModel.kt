package dev.zapstore.app.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.zapstore.app.AppConfig
import dev.zapstore.app.R
import dev.zapstore.app.Toasts
import dev.zapstore.app.ZapstoreApplication
import dev.zapstore.app.account.AccountStore
import dev.zapstore.iolite.AppCoordinate
import dev.zapstore.iolite.AppFilter
import dev.zapstore.iolite.AppRecord
import dev.zapstore.iolite.Iolite
import dev.zapstore.iolite.Query
import dev.zapstore.iolite.StackRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val MAX_STACK_NAME_LENGTH = 64
internal const val MAX_STACK_DESCRIPTION_LENGTH = 500

/** Lowercase letters and digits joined by `-`, at most 48 characters. */
internal fun stackIdentifier(name: String): String =
    name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString("-").take(48).trimEnd('-')
        .ifEmpty { "stack" }

/** Picks [stackIdentifier] when free, else adds `-2`, `-3`, … until one is not in [taken]. */
internal fun uniqueStackIdentifier(name: String, taken: Set<String>): String {
    val base = stackIdentifier(name)
    return generateSequence(2) { it + 1 }.map { "$base-$it" }.let { sequenceOf(base) + it }.first { it !in taken }
}

/** Coordinates of a stack just created or updated by [StackEditorViewModel]. */
data class SavedStack(val pubkey: String, val identifier: String)

data class StackEditorUiState(
    val signedIn: Boolean = false,
    val signingIn: Boolean = false,
    val signInError: String? = null,
    val searchQuery: String = "",
    val searchResults: List<AppRecord> = emptyList(),
    val saving: Boolean = false,
    val error: String? = null,
    val saved: SavedStack? = null,
)

private data class EditorActionState(
    val signingIn: Boolean = false,
    val signInError: String? = null,
    val saving: Boolean = false,
    val error: String? = null,
    val saved: SavedStack? = null,
)

/**
 * Shared state for creating a new public stack or editing an existing one: catalog app search,
 * in-sheet sign-in when signed out, and publishing the kind 30267 event via [Iolite.setStack].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StackEditorViewModel(
    private val iolite: Iolite,
    private val account: AccountStore,
    private val strings: (Int, Array<out Any>) -> String,
) : ViewModel() {
    private val searchQuery = MutableStateFlow("")
    private val action = MutableStateFlow(EditorActionState())

    private val searchResults: Flow<List<AppRecord>> = searchQuery
        .map(String::trim)
        .distinctUntilChanged()
        .flatMapLatest { query ->
            if (query.isEmpty()) flowOf(emptyList())
            else iolite.observeApps(AppFilter(search = query, limit = SEARCH_LIMIT))
        }

    /** Keeps the signed-in user's own stacks warm so new identifiers do not collide with remote ones. */
    private val userStacks: Flow<List<StackRecord>> = account.account
        .map { it?.pubkey }
        .distinctUntilChanged()
        .flatMapLatest { pubkey ->
            if (pubkey == null) flowOf(emptyList())
            else iolite.query(Query.stacks(pubkey), AppConfig.authorStacksQuery).map { it.items }
        }

    val uiState: StateFlow<StackEditorUiState> = combine(
        account.account,
        searchQuery,
        searchResults,
        action,
        userStacks,
    ) { account, query, results, state, _ ->
        StackEditorUiState(
            signedIn = account != null,
            signingIn = state.signingIn,
            signInError = state.signInError,
            searchQuery = query,
            searchResults = results,
            saving = state.saving,
            error = state.error,
            saved = state.saved,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), StackEditorUiState())

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
    }

    fun reset() {
        searchQuery.value = ""
        action.value = EditorActionState()
    }

    fun signIn() {
        if (action.value.signingIn) return
        action.update { it.copy(signingIn = true, signInError = null) }
        viewModelScope.launch {
            val error = runCatching { account.signIn() }.exceptionOrNull()?.let { it.message ?: strings(R.string.key_action_failed, emptyArray()) }
            action.update { it.copy(signingIn = false, signInError = error) }
        }
    }

    /** Creates a new public stack holding [apps], or updates [existingIdentifier] when given. */
    fun save(
        name: String,
        description: String,
        apps: List<AppCoordinate>,
        existingIdentifier: String? = null,
    ) {
        val title = name.trim()
        val distinctApps = apps.distinctBy(AppCoordinate::appId)
        if (title.isEmpty() || distinctApps.isEmpty() || action.value.saving) return
        action.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = runCatching {
                val signer = account.signer() ?: error(strings(R.string.sign_in_first, emptyArray()))
                val identifier = existingIdentifier ?: run {
                    val taken = iolite.query(Query.stacks(signer.publicKey)).first().items
                        .mapTo(HashSet(), StackRecord::identifier)
                    uniqueStackIdentifier(title, taken)
                }
                iolite.setStack(signer, identifier, title, distinctApps, description = description)
                SavedStack(signer.publicKey, identifier)
            }
            result.fold(
                onSuccess = { saved ->
                    val toastRes = if (existingIdentifier == null) R.string.toast_stack_created else R.string.toast_stack_updated
                    Toasts.show(strings(toastRes, arrayOf(title)))
                    action.update { it.copy(saving = false, saved = saved) }
                },
                onFailure = { e ->
                    action.update { it.copy(saving = false, error = e.message ?: strings(R.string.post_failed, emptyArray())) }
                },
            )
        }
    }

    companion object {
        private const val SEARCH_LIMIT = 8

        fun factory(app: ZapstoreApplication): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                StackEditorViewModel(app.iolite, app.account) { res, args -> app.getString(res, *args) }
            }
        }
    }
}

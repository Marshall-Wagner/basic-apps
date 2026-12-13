package dev.montb.basicsms.ui

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dev.montb.basicsms.BasicSmsApp
import dev.montb.basicsms.data.Conversation
import dev.montb.basicsms.data.MessageEntity
import dev.montb.basicsms.data.SmsImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MessagesViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = (app as BasicSmsApp).repository

    val conversations = repo.conversations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<Conversation>())

    /** null = idle; otherwise the in-progress/finished import status for the UI. */
    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState

    // The open thread's pages, cached in a scope of their own. cachedIn(viewModelScope) on every
    // open started a collector that lived as long as the ViewModel, so each thread visited kept
    // its pages in memory for the rest of the session. Now opening another thread cancels the
    // previous one's.
    private var threadAddress: String? = null
    private var threadScope: CoroutineScope? = null
    private var threadFlow: Flow<PagingData<MessageEntity>>? = null

    fun thread(address: String): Flow<PagingData<MessageEntity>> {
        threadFlow?.let { if (address == threadAddress) return it }
        threadScope?.cancel()
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        val flow = repo.messagesFor(address).cachedIn(scope)
        threadAddress = address
        threadScope = scope
        threadFlow = flow
        return flow
    }

    /** Fires when the SMS store changes. Collect it in a screen's own scope, so the observer
     *  behind it is registered only while that screen is showing. */
    fun smsChanges() = repo.smsChanges()

    fun markRead(address: String) = viewModelScope.launch { repo.markRead(address) }

    /** Send; a refusal (no valid number, the radio refused) is said, not crashed on. */
    fun send(address: String, body: String, subId: Int) = viewModelScope.launch {
        if (!repo.sendMessage(address, body, subId)) couldNotSend()
    }

    /** Send a failed message again. */
    fun retry(message: MessageEntity) = viewModelScope.launch {
        if (!repo.retry(message)) couldNotSend()
    }

    private fun couldNotSend() {
        Toast.makeText(getApplication(), "Couldn't send: check the number and signal", Toast.LENGTH_LONG).show()
    }

    fun importBackup(zipUri: Uri) {
        if (_importState.value is ImportState.Running) return
        _importState.value = ImportState.Running
        viewModelScope.launch(Dispatchers.IO) {
            _importState.value = try {
                val r = repo.importBackup(zipUri)
                ImportState.Done(r)
            } catch (e: Exception) {
                ImportState.Failed(e.message ?: "Unknown error")
            }
        }
    }

    fun clearImportState() { _importState.value = ImportState.Idle }

    sealed interface ImportState {
        data object Idle : ImportState
        data object Running : ImportState
        data class Done(val result: SmsImporter.Result) : ImportState
        data class Failed(val message: String) : ImportState
    }
}

package com.autka.data.access

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationResponse

@HiltViewModel
class BackendAccessViewModel @Inject constructor(
    private val session: AccessSession,
) : ViewModel() {
    val enabled: Boolean get() = AutkaAccess.enabled
    val signedIn = session.signedIn

    enum class Operation { Idle, Working, Failed }

    private val operationState = MutableStateFlow(Operation.Idle)
    val operation = operationState.asStateFlow()

    private val signIns = Channel<Unit>(Channel.CONFLATED)
    val completedSignIns = signIns.receiveAsFlow()

    fun beginSignIn(): Boolean {
        if (!enabled || signedIn.value != false || operation.value == Operation.Working) return false
        operationState.value = Operation.Working
        return true
    }

    fun finishSignIn(response: AuthorizationResponse?, failed: Boolean) {
        if (response == null) {
            operationState.value = if (failed) Operation.Failed else Operation.Idle
        } else {
            runOperation(onSuccess = { signIns.trySend(Unit) }) { session.signIn(response) }
        }
    }

    fun signOut() {
        if (operation.value != Operation.Working) runOperation { session.signOut() }
    }

    private fun runOperation(onSuccess: () -> Unit = {}, block: () -> Unit) {
        operationState.value = Operation.Working
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                operationState.value = Operation.Idle
                onSuccess()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                operationState.value = Operation.Failed
            }
        }
    }
}

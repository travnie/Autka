package com.autka

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.autka.data.access.AutkaAccess
import com.autka.data.access.BackendAccessViewModel
import com.autka.ui.AutkaApp
import com.autka.ui.theme.AutkaTheme
import dagger.hilt.android.AndroidEntryPoint
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val access: BackendAccessViewModel by viewModels()
    private var authorizationService: AuthorizationService? = null
    private val signIn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val response = data?.let(AuthorizationResponse::fromIntent)
        val error = data?.let(AuthorizationException::fromIntent)
        val failed = error != null && error != AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW
        access.finishSignIn(response, failed)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AutkaTheme {
                AutkaApp(access, onSignIn = ::openSignIn)
            }
        }
    }

    override fun onDestroy() {
        authorizationService?.dispose()
        super.onDestroy()
    }

    private fun openSignIn() {
        if (!access.beginSignIn()) return
        try {
            val service = authorizationService ?: AuthorizationService(this).also { authorizationService = it }
            signIn.launch(service.getAuthorizationRequestIntent(AutkaAccess.authorizationRequest()))
        } catch (_: RuntimeException) {
            access.finishSignIn(response = null, failed = true)
        }
    }
}

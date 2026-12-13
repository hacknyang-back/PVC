package com.hacknyang.pvm.autofill

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import com.hacknyang.pvm.R
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android's passkey provider (Android 14 and later). Like the autofill service it never opens the
 * vault: it only offers "save to 금고냥" and "open 금고냥" lines. Everything else happens in
 * [PasskeyActivity] after the fingerprint or the vault password.
 */
@RequiresApi(34)
class PasskeyService : CredentialProviderService() {
    companion object {
        private val codes = AtomicInteger(1)

        fun pending(context: Context, action: String, extras: Intent.() -> Unit = {}): PendingIntent {
            val intent = Intent(context, PasskeyActivity::class.java).setAction(action).apply(extras)
            return PendingIntent.getActivity(context, codes.getAndIncrement(), intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        // Passwords are saved in the app itself; only passkeys are offered here.
        if (request !is BeginCreatePublicKeyCredentialRequest) return callback.onResult(BeginCreateCredentialResponse())
        val entry = CreateEntry.Builder(getString(R.string.app_name), pending(this, PasskeyActivity.ACTION_CREATE))
            .setDescription(getString(R.string.passkey_create_entry))
            .build()
        callback.onResult(BeginCreateCredentialResponse(createEntries = listOf(entry)))
    }

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        if (request.beginGetCredentialOptions.none { it is BeginGetPublicKeyCredentialOption }) {
            return callback.onResult(BeginGetCredentialResponse())
        }
        // The vault is locked: which passkeys exist is not known until it is opened.
        val open = AuthenticationAction(getString(R.string.passkey_open_action), pending(this, PasskeyActivity.ACTION_UNLOCK))
        callback.onResult(BeginGetCredentialResponse(authenticationActions = listOf(open)))
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)
    }
}

package com.hacknyang.pvm.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.hacknyang.pvm.R
import javax.crypto.Cipher

/**
 * The only screen host. No intent data is read, nothing is put into saved state, and the window
 * is excluded from screenshots and from the recent-apps preview.
 */
class MainActivity : FragmentActivity() {
    private val model: AppModel by viewModels()

    private val prompter = BioPrompter { cipher, enrol, onSuccess, onGaveUp -> prompt(cipher, enrol, onSuccess, onGaveUp) }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Saved state is not handed on: no screen of this app may be rebuilt from a Bundle.
        super.onCreate(null)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        model.prompter = prompter
        setContent { PvmTheme { App(model) } }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the foreground locks at once (ADR-019). A rotation is not leaving.
        if (!isChangingConfigurations) model.lock(byOwner = false)
    }

    override fun onDestroy() {
        if (model.prompter === prompter) model.prompter = null
        super.onDestroy()
    }

    private fun prompt(cipher: Cipher, enrol: Boolean, onSuccess: (Cipher) -> Unit, onGaveUp: () -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                // Only a cipher that the sensor has unlocked counts; a bare success callback opens nothing.
                val unlocked = result.cryptoObject?.cipher
                if (unlocked == null) onGaveUp() else onSuccess(unlocked)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onGaveUp()
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(if (enrol) R.string.bio_prompt_enrol_title else R.string.bio_prompt_unlock_title))
            .setSubtitle(getString(R.string.bio_prompt_subtitle))
            .setNegativeButtonText(getString(R.string.action_cancel))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }
}

package com.hacknyang.pvm.ui

import android.content.ActivityNotFoundException
import android.content.Intent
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
private const val REQUEST_SAVE_BACKUP = 4101
private const val REQUEST_OPEN_BACKUP = 4102

class MainActivity : FragmentActivity() {
    private val model: AppModel by viewModels()

    private val prompter = BioPrompter { cipher, enrol, onSuccess, onGaveUp -> prompt(cipher, enrol, onSuccess, onGaveUp) }
    private val savePicker: (String) -> Boolean = { name -> openSavePicker(name) }
    private val openPicker: () -> Boolean = { openFilePicker() }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Saved state is not handed on: no screen of this app may be rebuilt from a Bundle.
        super.onCreate(null)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        model.prompter = prompter
        model.saveBackupTo = savePicker
        model.openBackupFrom = openPicker
        setContent { PvmTheme { App(model) } }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the foreground locks at once (ADR-019). A rotation is not leaving.
        if (!isChangingConfigurations) model.lock(byOwner = false)
    }

    /**
     * The plain request-code call is used on purpose. The newer result API restores its bookkeeping
     * from saved instance state, which this activity never accepts, so a result arriving after a
     * rotation would be lost.
     */
    @Suppress("DEPRECATION")
    private fun openSavePicker(name: String): Boolean {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, name)
        return try {
            startActivityForResult(intent, REQUEST_SAVE_BACKUP)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun openFilePicker(): Boolean {
        // Any type: file managers label .kdbx files in different ways. The file is checked after it is read.
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        return try {
            startActivityForResult(intent, REQUEST_OPEN_BACKUP)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    @Deprecated("See openSavePicker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // Only the address of the chosen place is taken from the result. Nothing else in it is read.
        if (requestCode == REQUEST_SAVE_BACKUP) model.backupDestination(if (resultCode == RESULT_OK) data?.data else null)
        if (requestCode == REQUEST_OPEN_BACKUP && resultCode == RESULT_OK) model.restoreSource(data?.data)
    }

    override fun onDestroy() {
        if (model.prompter === prompter) model.prompter = null
        if (model.saveBackupTo === savePicker) model.saveBackupTo = null
        if (model.openBackupFrom === openPicker) model.openBackupFrom = null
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

package com.hacknyang.pvm.ui

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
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
private const val REQUEST_SYNC_TARGET = 4103

/** How long the print dialog may stay over the card page before the vault locks anyway (ADR-024). */
private const val PRINT_HOLD_MS = 3 * 60 * 1000L

class MainActivity : FragmentActivity() {
    private val model: AppModel by viewModels()

    private val prompter = BioPrompter { cipher, enrol, onSuccess, onGaveUp -> prompt(cipher, enrol, onSuccess, onGaveUp) }
    private val savePicker: (String) -> Boolean = { name -> openSavePicker(name) }
    private val openPicker: () -> Boolean = { openFilePicker() }
    private val syncPicker: (String) -> Boolean = { name -> openSyncPicker(name) }
    private val printer: (String) -> Boolean = { code -> printCard(code) }
    private val handler = Handler(Looper.getMainLooper())
    private val lockAfterPrintHold = Runnable { model.lock(byOwner = false) }

    /** A screen turned off during printing locks at once, as it would without the print dialog. */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (model.holdingForPrint) {
                handler.removeCallbacks(lockAfterPrintHold)
                model.lock(byOwner = false)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Saved state is not handed on: no screen of this app may be rebuilt from a Bundle.
        super.onCreate(null)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // The page tops are light: dark status bar icons, light ones in the dark theme.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        SiteIcons.init(applicationContext)
        model.prompter = prompter
        model.saveBackupTo = savePicker
        model.openBackupFrom = openPicker
        model.pickSyncTarget = syncPicker
        model.printCardWith = printer
        // ACTION_SCREEN_OFF comes from the system only; other apps cannot send it here.
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { PvmTheme { App(model) } }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(lockAfterPrintHold)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the foreground locks at once (ADR-019). A rotation is not leaving. The one
        // exception is the system print dialog over the card page: it waits a short time (ADR-024).
        if (isChangingConfigurations) return
        if (model.holdingForPrint) handler.postDelayed(lockAfterPrintHold, PRINT_HOLD_MS) else model.lock(byOwner = false)
    }

    private fun printCard(code: String): Boolean {
        val manager = getSystemService(PrintManager::class.java) ?: return false
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
            .build()
        return try {
            manager.print(getString(R.string.card_print_heading), CardPrintAdapter(this, code) { model.printFinished() }, attributes)
            true
        } catch (e: RuntimeException) {
            false
        }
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

    /** The place for automatic backups, kept with a lasting permission (for example a Google Drive folder). */
    @Suppress("DEPRECATION")
    private fun openSyncPicker(name: String): Boolean {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, name)
            .addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return try {
            startActivityForResult(intent, REQUEST_SYNC_TARGET)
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
        if (requestCode == REQUEST_SYNC_TARGET) model.syncTargetChosen(if (resultCode == RESULT_OK) data?.data else null)
        if (requestCode == REQUEST_OPEN_BACKUP) {
            if (resultCode == RESULT_OK) model.restoreSource(data?.data) else model.pickerClosed()
        }
    }

    override fun onDestroy() {
        if (model.prompter === prompter) model.prompter = null
        if (model.saveBackupTo === savePicker) model.saveBackupTo = null
        if (model.openBackupFrom === openPicker) model.openBackupFrom = null
        if (model.pickSyncTarget === syncPicker) model.pickSyncTarget = null
        if (model.printCardWith === printer) model.printCardWith = null
        handler.removeCallbacks(lockAfterPrintHold)
        unregisterReceiver(screenOff)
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

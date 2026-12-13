package com.hacknyang.pvm.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.widget.RemoteViews
import com.hacknyang.pvm.R

/**
 * Android's autofill: when a login form appears in another app or a browser, offers one line,
 * "금고냥으로 채우기". Nothing from the vault is read here and the vault is not opened: tapping the
 * line starts [FillActivity], which asks for the fingerprint or the vault password, lets the person
 * pick an item and hands back only that item's id and password. Saving new logins is not offered.
 */
class PvmAutofillService : AutofillService() {

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return callback.onSuccess(null)
        val target = FormParser.parse(structure)
        // Never fill into this app's own screens (their fields also opt out of autofill), and only
        // when there is a password field to fill.
        val own = structure.activityComponent.className.let { it.startsWith("com.hacknyang.pvm.ui.") || it.startsWith("com.hacknyang.pvm.autofill.") }
        if (target == null || own) return callback.onSuccess(null)

        val intent = Intent(this, FillActivity::class.java)
            .putExtra(FillActivity.EXTRA_USERNAME_IDS, target.usernameIds.toTypedArray())
            .putExtra(FillActivity.EXTRA_PASSWORD_IDS, target.passwordIds.toTypedArray())
            .putExtra(FillActivity.EXTRA_WEB_DOMAIN, target.webDomain)
            .putExtra(FillActivity.EXTRA_PACKAGE, target.packageName)
        // Each request gets its own PendingIntent: a later form must not reuse an earlier one's fields.
        val sender = PendingIntent.getActivity(
            this, request.id, intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE,
        ).intentSender

        val views = RemoteViews(packageName, R.layout.autofill_item).apply {
            setTextViewText(R.id.autofill_text, getString(R.string.autofill_offer))
        }
        val ids = target.usernameIds + target.passwordIds
        // The menu-presentation builder is deprecated from Android 13 but works on every version this app supports.
        @Suppress("DEPRECATION")
        val dataset = Dataset.Builder(views).apply {
            for (id in ids) setValue(id, null)
            setAuthentication(sender)
        }.build()
        callback.onSuccess(FillResponse.Builder().addDataset(dataset).build())
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        // No SaveInfo is ever sent, so this is not called; answer it anyway without reading anything.
        callback.onSuccess()
    }
}

/** The fields of one login form, and where it is. */
data class FormTarget(
    val usernameIds: List<AutofillId>,
    val passwordIds: List<AutofillId>,
    val webDomain: String?,
    val packageName: String,
)

object FormParser {
    private val PASSWORD_WORDS = listOf("password", "passwd", "pass", "pwd", "pw", "비밀번호", "비번", "암호")
    private val USERNAME_WORDS = listOf("username", "user", "login", "email", "mail", "account", "id", "아이디", "이메일", "계정")

    private class Field(val id: AutofillId, val kind: Kind)
    private enum class Kind { USERNAME, PASSWORD, TEXT }

    fun parse(structure: AssistStructure): FormTarget? {
        val fields = ArrayList<Field>()
        var webDomain: String? = null
        fun visit(node: AssistStructure.ViewNode) {
            if (webDomain == null && !node.webDomain.isNullOrBlank()) webDomain = node.webDomain
            val id = node.autofillId
            if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT && node.visibility == View.VISIBLE) {
                fields += Field(id, kindOf(node))
            }
            for (i in 0 until node.childCount) visit(node.getChildAt(i))
        }
        for (i in 0 until structure.windowNodeCount) visit(structure.getWindowNodeAt(i).rootViewNode)

        val passwords = fields.filter { it.kind == Kind.PASSWORD }
        if (passwords.isEmpty()) return null
        var usernames = fields.filter { it.kind == Kind.USERNAME }.map { it.id }
        if (usernames.isEmpty()) {
            // The plain text field just before the first password field is the id field.
            val before = fields.takeWhile { it !== passwords.first() }.lastOrNull { it.kind == Kind.TEXT }
            usernames = listOfNotNull(before?.id)
        }
        return FormTarget(usernames, passwords.map { it.id }, webDomain, structure.activityComponent.packageName)
    }

    private fun kindOf(node: AssistStructure.ViewNode): Kind {
        val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
        if (hints.any { it.contains("password") }) return Kind.PASSWORD
        if (hints.any { it.contains("username") || it.contains("email") }) return Kind.USERNAME

        val type = node.inputType
        val variation = type and InputType.TYPE_MASK_VARIATION
        val cls = type and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            )
        ) return Kind.PASSWORD
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return Kind.PASSWORD
        if (cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            return Kind.USERNAME
        }

        val html = node.htmlInfo
        if (html != null && html.tag.equals("input", ignoreCase = true)) {
            val htmlType = html.attributes?.firstOrNull { it.first.equals("type", ignoreCase = true) }?.second?.lowercase()
            if (htmlType == "password") return Kind.PASSWORD
            if (htmlType == "email") return Kind.USERNAME
        }

        val words = listOfNotNull(node.idEntry, node.hint?.toString(), node.contentDescription?.toString()).joinToString(" ").lowercase()
        if (PASSWORD_WORDS.any { words.contains(it) }) return Kind.PASSWORD
        if (USERNAME_WORDS.any { w -> Regex("(^|[^a-z])${Regex.escape(w)}([^a-z]|$)").containsMatchIn(words) || (w.any { it.code > 127 } && words.contains(w)) }) {
            return Kind.USERNAME
        }
        return Kind.TEXT
    }
}

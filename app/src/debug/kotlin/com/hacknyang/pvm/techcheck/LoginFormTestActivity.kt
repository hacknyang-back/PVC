package com.hacknyang.pvm.techcheck

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Debug builds only: a login form like another app's, to check the autofill service end to end. */
class LoginFormTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad * 3, pad, pad)
                addView(TextView(this@LoginFormTestActivity).apply { text = "시험용 로그인 화면 (debug)" ; textSize = 20f })
                addView(EditText(this@LoginFormTestActivity).apply {
                    hint = "아이디"
                    contentDescription = "test-username"
                    setAutofillHints("username")
                    inputType = InputType.TYPE_CLASS_TEXT
                })
                addView(EditText(this@LoginFormTestActivity).apply {
                    hint = "비밀번호"
                    contentDescription = "test-password"
                    setAutofillHints("password")
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                })
            },
        )
    }
}
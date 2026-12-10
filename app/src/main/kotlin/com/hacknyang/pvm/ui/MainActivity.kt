package com.hacknyang.pvm.ui

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView
import com.hacknyang.pvm.R

/** Placeholder launcher for the 4.1 technical check. The real UI comes after 4.1 is approved. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        setContentView(TextView(this).apply { setText(R.string.techcheck_placeholder) })
    }
}

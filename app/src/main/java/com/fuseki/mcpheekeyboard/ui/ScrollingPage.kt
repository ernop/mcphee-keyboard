package com.fuseki.mcpheekeyboard.ui

import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.FrameLayout.LayoutParams.MATCH_PARENT
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R

/**
 * [page] in a frame that gives way to the system bars and to the keyboard. A page that did so itself would keep its
 * height and get a padding, and a ScrollView brings the field with the caret into view only when it becomes smaller.
 */
fun framed(page: ScrollView): FrameLayout = FrameLayout(page.context).apply {
    setBackgroundColor(ContextCompat.getColor(context, R.color.primary))
    fitsSystemWindows = true
    addView(page, LayoutParams(MATCH_PARENT, MATCH_PARENT))
}

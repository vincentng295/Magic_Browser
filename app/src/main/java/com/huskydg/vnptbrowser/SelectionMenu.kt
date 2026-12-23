package com.huskydg.vnptbrowser

import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView

private const val ID_SEARCH = 0x4d42 // any id that doesn't clash with the WebView's own items

/** Adds "Search in new tab" to the WebView's text selection toolbar (next to Copy, Share, Select all...). */
class SelectionMenu(private val web: WebView, private val inner: ActionMode.Callback, private val search: (String) -> Unit) : ActionMode.Callback2() {
    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean =
        inner.onCreateActionMode(mode, menu).also { if (it) addItem(menu) }

    // Chromium may rebuild the menu here, so add the item again if it's gone
    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
        val changed = inner.onPrepareActionMode(mode, menu)
        return addItem(menu) || changed
    }

    private fun addItem(menu: Menu): Boolean {
        if (menu.findItem(ID_SEARCH) != null) return false
        menu.add(Menu.NONE, ID_SEARCH, Menu.NONE, R.string.lp_search_tab)
        return true
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (item.itemId != ID_SEARCH) return inner.onActionItemClicked(mode, item)
        web.evaluateJavascript("String(window.getSelection())") { json ->
            val s = try { org.json.JSONTokener(json).nextValue() as? String } catch (e: Exception) { null }
            mode.finish()
            if (!s.isNullOrBlank()) search(s.trim())
        }
        return true
    }

    override fun onDestroyActionMode(mode: ActionMode) = inner.onDestroyActionMode(mode)

    override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
        if (inner is ActionMode.Callback2) inner.onGetContentRect(mode, view, outRect)
        else super.onGetContentRect(mode, view, outRect)
    }
}

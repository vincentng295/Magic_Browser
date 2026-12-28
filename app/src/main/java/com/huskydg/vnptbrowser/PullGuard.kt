package com.huskydg.vnptbrowser

/**
 * Pull-to-refresh only sees WebView.scrollY, which stays 0 while an element inside the page scrolls (dialogs, chat
 * panes, app shells). At each touch the page says whether that gesture belongs to it.
 */
object PullGuard {
    const val BRIDGE = "__mvPull"

    // Block when: an inner scroller is not at its top, the touch is in a scrollable dialog / fixed overlay (even at
    // its top), or the page opted out with overscroll-behavior or touch-action.
    val script = """
(function () {
  var bridge = window.$BRIDGE;
  if (!bridge) return;
  addEventListener('touchstart', function (e) {
    var block = false, scroller = false, overlay = false;
    try {
      if (window !== window.top && document.scrollingElement && document.scrollingElement.scrollTop > 0) block = true;
      var path = e.composedPath();
      for (var i = 0; i < path.length; i++) {
        var n = path[i];
        if (!n || n.nodeType !== 1) continue;
        var s = getComputedStyle(n);
        if (/contain|none/.test(s.overscrollBehaviorY) || s.touchAction === 'none') block = true;
        if (n === document.body || n === document.documentElement) continue;
        if (/auto|scroll|overlay/.test(s.overflowY) && n.scrollHeight > n.clientHeight + 1) {
          scroller = true;
          if (n.scrollTop > 0) block = true;
        }
        if (s.position === 'fixed' || n.tagName === 'DIALOG' || n.getAttribute('aria-modal') === 'true' ||
            n.getAttribute('role') === 'dialog') overlay = true;
      }
    } catch (x) {}
    bridge.touch(block || (scroller && overlay));
  }, { capture: true, passive: true });
})();
"""
}

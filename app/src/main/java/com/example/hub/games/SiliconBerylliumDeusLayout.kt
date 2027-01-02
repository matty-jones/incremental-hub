package com.example.hub.games

/**
 * Touch and keyboard stand-in for Silicon Beryllium Deus.
 * The live canvas listens for mouse and keyboard only. This script is
 * scoped to that document, installs once, and does not change game rules.
 */
object SiliconBerylliumDeusLayout {
    const val MARKER = "hub-sbd-input"
    const val CANCEL_MARKER = "hub-sbd-cancel"

    fun injectionScript(): String =
        "(function(){" +
            "function canvasEl(){ return document.getElementById('screen'); }" +
            "function syncPad(){ if (window.__hubSbdSyncPad) window.__hubSbdSyncPad(); }" +
            "function viewSize(){" +
            " var root = document.documentElement;" +
            " var width = (root && root.clientWidth) || window.innerWidth || 0;" +
            " var height = (root && root.clientHeight) || window.innerHeight || 0;" +
            " if (width <= 0) width = window.innerWidth || 0;" +
            " if (height <= 0) height = window.innerHeight || 0;" +
            " return {width: width, height: height};" +
            "}" +
            "function fitCanvas(){" +
            " var canvas = canvasEl(); if (!canvas) return;" +
            " var root = document.documentElement, body = document.body;" +
            " if (root) { root.style.height = '100%'; root.style.overflow = 'hidden'; }" +
            " if (body) { body.style.height = '100%'; body.style.minHeight = '100vh'; body.style.overflow = 'hidden'; }" +
            " var view = viewSize();" +
            " var width = view.width, height = view.height;" +
            " if (width <= 0 || height <= 0) return;" +
            " var cssW = Math.min(width, height * 3 / 2);" +
            " var cssH = cssW * 2 / 3;" +
            " canvas.style.width = cssW + 'px';" +
            " canvas.style.height = cssH + 'px';" +
            " canvas.style.left = ((width - cssW) / 2) + 'px';" +
            " canvas.style.top = ((height - cssH) / 2) + 'px';" +
            " canvas.style.transform = 'none';" +
            "}" +
            "if (!window.__hubSbdFit) {" +
            " window.__hubSbdFit = true;" +
            " window.addEventListener('resize', fitCanvas);" +
            " if (window.visualViewport) {" +
            "  window.visualViewport.addEventListener('resize', fitCanvas);" +
            "  window.visualViewport.addEventListener('scroll', fitCanvas);" +
            " }" +
            "}" +
            "fitCanvas();" +
            "if (window.__hubSbdInput) { syncPad(); return '$MARKER'; }" +
            "if (!canvasEl()) {" +
            " if (!window.__hubSbdRetry) {" +
            "  window.__hubSbdRetry = setInterval(function(){" +
            "   if (!canvasEl()) return;" +
            "   clearInterval(window.__hubSbdRetry); window.__hubSbdRetry = null;" +
            "   window.__hubSbdInstall && window.__hubSbdInstall();" +
            "  }, 200);" +
            " }" +
            " window.__hubSbdInstall = install;" +
            " return '$MARKER';" +
            "}" +
            "return install();" +
            "function install(){" +
            " var canvas = canvasEl();" +
            " if (!canvas) return '$MARKER';" +
            " fitCanvas();" +
            " if (window.__hubSbdInput) { syncPad(); return '$MARKER'; }" +
            " window.__hubSbdInput = true;" +
            " canvas.style.touchAction = 'none';" +
            " var active = null;" +
            " var last = null;" +
            " var suppressUntil = 0;" +
            " function pointOf(touch){ return {clientX: touch.clientX, clientY: touch.clientY}; }" +
            " function mouse(type, point, buttons){" +
            "  var ev = new MouseEvent(type, {bubbles:true, cancelable:true, view:window," +
            "   clientX: point.clientX, clientY: point.clientY, button:0, buttons: buttons});" +
            "  (type === 'mousemove' || type === 'mouseup' ? window : canvasEl() || canvas).dispatchEvent(ev);" +
            " }" +
            " function release(){" +
            "  if (active == null) return;" +
            "  var point = last || {clientX:0, clientY:0};" +
            "  mouse('mousemove', point, 0);" +
            "  mouse('mouseup', point, 0);" +
            "  active = null;" +
            "  last = null;" +
            "  suppressUntil = Date.now() + 700;" +
            " }" +
            " window.__hubSbdCancelGesture = release;" +
            " function tracked(e){" +
            "  if (active == null || !e.changedTouches) return null;" +
            "  for (var i = 0; i < e.changedTouches.length; i++) {" +
            "   if (e.changedTouches[i].identifier === active) return e.changedTouches[i];" +
            "  }" +
            "  return null;" +
            " }" +
            " function onStart(e){" +
            "  if (e.target && e.target.closest && e.target.closest('#hub-sbd-pad')) return;" +
            "  var live = canvasEl();" +
            "  if (!live) return;" +
            "  if (e.target !== live && !(e.target && live.contains && live.contains(e.target))) return;" +
            "  if (!e.changedTouches || !e.changedTouches.length) return;" +
            "  e.preventDefault();" +
            "  var touch = e.changedTouches[0];" +
            "  active = touch.identifier;" +
            "  last = pointOf(touch);" +
            "  suppressUntil = Date.now() + 700;" +
            "  mouse('mousemove', last, 0);" +
            "  mouse('mousedown', last, 1);" +
            " }" +
            " function onMove(e){" +
            "  var touch = tracked(e);" +
            "  if (!touch) return;" +
            "  e.preventDefault();" +
            "  last = pointOf(touch);" +
            "  mouse('mousemove', last, 1);" +
            " }" +
            " function onEnd(e){" +
            "  if (active == null) return;" +
            "  var touch = tracked(e);" +
            "  if (!touch && e.type !== 'touchcancel') return;" +
            "  if (touch) last = pointOf(touch);" +
            "  e.preventDefault();" +
            "  release();" +
            " }" +
            " function ignoreCompat(e){" +
            "  if (!e.isTrusted) return;" +
            "  if (active == null && Date.now() >= suppressUntil) return;" +
            "  e.stopImmediatePropagation();" +
            "  e.preventDefault();" +
            " }" +
            " canvas.addEventListener('touchstart', onStart, {passive:false});" +
            " document.addEventListener('touchmove', onMove, {passive:false, capture:true});" +
            " document.addEventListener('touchend', onEnd, {passive:false, capture:true});" +
            " document.addEventListener('touchcancel', onEnd, {passive:false, capture:true});" +
            " ['mousedown','mousemove','mouseup','click'].forEach(function(type){" +
            "  window.addEventListener(type, ignoreCompat, true);" +
            "  canvas.addEventListener(type, ignoreCompat, true);" +
            " });" +
            " document.addEventListener('visibilitychange', function(){ if (document.hidden) release(); });" +
            " window.addEventListener('pagehide', release);" +
            " window.addEventListener('resize', release);" +
            " var pad = document.createElement('div');" +
            " pad.id = 'hub-sbd-pad';" +
            " pad.setAttribute('aria-hidden','true');" +
            " pad.style.cssText = 'position:fixed;left:0;right:0;bottom:8px;display:none;justify-content:space-between;padding:0 12px;z-index:20;pointer-events:none;';" +
            " function holdButton(label, code){" +
            "  var b = document.createElement('button');" +
            "  b.type = 'button'; b.textContent = label;" +
            "  b.style.cssText = 'pointer-events:auto;min-width:56px;min-height:48px;margin:0 4px;background:#111;color:#eee;border:1px solid #888;font:16px sans-serif;';" +
            "  function down(ev){ ev.preventDefault(); window.dispatchEvent(new KeyboardEvent('keydown', {code:code, key:code, bubbles:true})); }" +
            "  function up(ev){ ev.preventDefault(); window.dispatchEvent(new KeyboardEvent('keyup', {code:code, key:code, bubbles:true})); }" +
            "  b.addEventListener('touchstart', down, {passive:false});" +
            "  b.addEventListener('touchend', up, {passive:false});" +
            "  b.addEventListener('touchcancel', up, {passive:false});" +
            "  b.addEventListener('mousedown', down);" +
            "  b.addEventListener('mouseup', up);" +
            "  return b;" +
            " }" +
            " var left = document.createElement('div'); left.style.pointerEvents='none';" +
            " left.appendChild(holdButton('Left','ArrowLeft'));" +
            " left.appendChild(holdButton('Right','ArrowRight'));" +
            " var right = document.createElement('div'); right.style.pointerEvents='none';" +
            " right.appendChild(holdButton('Jump','Space'));" +
            " pad.appendChild(left); pad.appendChild(right);" +
            " document.body.appendChild(pad);" +
            " window.__hubSbdSyncPad = function(){" +
            "  var mine = false;" +
            "  try { mine = !!(window.sibede && window.sibede.screens && window.sibede.mouseScreen && window.sibede.screens.mineInput); } catch (e) {}" +
            "  try { if (!mine && window.sibede && window.sibede.transition && window.sibede.transition.mineVisible) mine = true; } catch (e) {}" +
            "  pad.style.display = mine ? 'flex' : 'none';" +
            " };" +
            " setInterval(window.__hubSbdSyncPad, 400);" +
            " window.__hubSbdSyncPad();" +
            " return '$MARKER';" +
            "}" +
            "})()"

    fun cancelGestureScript(): String =
        "(function(){ if (window.__hubSbdCancelGesture) window.__hubSbdCancelGesture(); return '$CANCEL_MARKER'; })()"
}

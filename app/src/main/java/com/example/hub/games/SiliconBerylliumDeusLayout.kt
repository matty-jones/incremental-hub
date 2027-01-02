package com.example.hub.games

/**
 * Touch and keyboard stand-in for Silicon Beryllium Deus.
 * The live canvas listens for mouse and keyboard only. This script is
 * scoped to that document, installs once, and does not change game rules.
 */
object SiliconBerylliumDeusLayout {
    const val MARKER = "hub-sbd-input"

    fun injectionScript(): String =
        "(function(){" +
            "if (window.__hubSbdInput) { if (window.__hubSbdSyncPad) window.__hubSbdSyncPad(); return '$MARKER'; }" +
            "window.__hubSbdInput = true;" +
            "var canvas = document.getElementById('screen');" +
            "if (!canvas) return '$MARKER';" +
            "canvas.style.touchAction = 'none';" +
            "var active = null;" +
            "function mouse(type, touch, buttons){" +
            " var ev = new MouseEvent(type, {bubbles:true, cancelable:true, view:window," +
            "  clientX: touch.clientX, clientY: touch.clientY, button:0, buttons: buttons});" +
            " (type === 'mousemove' || type === 'mouseup' ? window : canvas).dispatchEvent(ev);" +
            "}" +
            "function onStart(e){" +
            " if (e.target && e.target.closest && e.target.closest('#hub-sbd-pad')) return;" +
            " if (!e.changedTouches || !e.changedTouches.length) return;" +
            " e.preventDefault();" +
            " var t = e.changedTouches[0];" +
            " active = t.identifier;" +
            " mouse('mousemove', t, 0);" +
            " mouse('mousedown', t, 1);" +
            "}" +
            "function onMove(e){" +
            " if (active == null || !e.changedTouches) return;" +
            " for (var i = 0; i < e.changedTouches.length; i++) {" +
            "  var t = e.changedTouches[i];" +
            "  if (t.identifier !== active) continue;" +
            "  e.preventDefault();" +
            "  mouse('mousemove', t, 1);" +
            " }" +
            "}" +
            "function onEnd(e){" +
            " if (active == null || !e.changedTouches) return;" +
            " for (var i = 0; i < e.changedTouches.length; i++) {" +
            "  var t = e.changedTouches[i];" +
            "  if (t.identifier !== active) continue;" +
            "  e.preventDefault();" +
            "  mouse('mousemove', t, 0);" +
            "  mouse('mouseup', t, 0);" +
            "  active = null;" +
            " }" +
            "}" +
            "canvas.addEventListener('touchstart', onStart, {passive:false});" +
            "canvas.addEventListener('touchmove', onMove, {passive:false});" +
            "canvas.addEventListener('touchend', onEnd, {passive:false});" +
            "canvas.addEventListener('touchcancel', onEnd, {passive:false});" +
            "var pad = document.createElement('div');" +
            "pad.id = 'hub-sbd-pad';" +
            "pad.setAttribute('aria-hidden','true');" +
            "pad.style.cssText = 'position:fixed;left:0;right:0;bottom:8px;display:none;justify-content:space-between;padding:0 12px;z-index:20;pointer-events:none;';" +
            "function holdButton(label, code){" +
            " var b = document.createElement('button');" +
            " b.type = 'button'; b.textContent = label;" +
            " b.style.cssText = 'pointer-events:auto;min-width:56px;min-height:48px;margin:0 4px;background:#111;color:#eee;border:1px solid #888;font:16px sans-serif;';" +
            " function down(ev){ ev.preventDefault(); window.dispatchEvent(new KeyboardEvent('keydown', {code:code, key:code, bubbles:true})); }" +
            " function up(ev){ ev.preventDefault(); window.dispatchEvent(new KeyboardEvent('keyup', {code:code, key:code, bubbles:true})); }" +
            " b.addEventListener('touchstart', down, {passive:false});" +
            " b.addEventListener('touchend', up, {passive:false});" +
            " b.addEventListener('touchcancel', up, {passive:false});" +
            " b.addEventListener('mousedown', down);" +
            " b.addEventListener('mouseup', up);" +
            " return b;" +
            "}" +
            "var left = document.createElement('div'); left.style.pointerEvents='none';" +
            "left.appendChild(holdButton('Left','ArrowLeft'));" +
            "left.appendChild(holdButton('Right','ArrowRight'));" +
            "var right = document.createElement('div'); right.style.pointerEvents='none';" +
            "right.appendChild(holdButton('Jump','Space'));" +
            "pad.appendChild(left); pad.appendChild(right);" +
            "document.body.appendChild(pad);" +
            "window.__hubSbdSyncPad = function(){" +
            " var mine = false;" +
            " try { mine = !!(window.sibede && window.sibede.screens && window.sibede.mouseScreen && window.sibede.screens.mineInput); } catch (e) {}" +
            " try { if (!mine && window.sibede && window.sibede.transition && window.sibede.transition.mineVisible) mine = true; } catch (e) {}" +
            " pad.style.display = mine ? 'flex' : 'none';" +
            "};" +
            "setInterval(window.__hubSbdSyncPad, 400);" +
            "window.__hubSbdSyncPad();" +
            "return '$MARKER';" +
            "})()"
}

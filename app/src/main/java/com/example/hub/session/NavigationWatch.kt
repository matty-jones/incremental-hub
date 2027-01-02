package com.example.hub.session

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a navigation probe can see without trusting a WebView completion callback.
 */
enum class NavigationObservation {
    BOOTSTRAP_VISIBLE,
    NAVIGATION_PENDING,
    DOCUMENT_LOADING,
    GAME_LOADED_NOT_READY,
    JAVASCRIPT_UNAVAILABLE,
    JAVASCRIPT_TIMED_OUT,
    NATIVE_OFFLINE_COMPUTING,
    RENDERER_FAILED,
    PLAYABLE,
}

/**
 * Classifies a document probe. A JavaScript timeout is its own observation.
 * It does not mean the bootstrap page is still showing. A committed game
 * document whose parser is still waiting on a script is [DOCUMENT_LOADING],
 * not an uncommitted navigation.
 */
object NavigationWatch {
    const val PENDING_BUDGET_MS = 8_000L
    const val READY_BUDGET_MS = 30_000L
    const val PROBE_INTERVAL_MS = 1_000L

    /**
     * Stamps the navigation and records passive load events. It does not
     * replace responses or scan the document for game state.
     */
    fun observerScript(navigationId: Long, token: String): String {
        val safe = token.filter { it.isDigit() || it == 't' }
        return "(function(){" +
            "window.__hubNav={id:$navigationId,token:'$safe'};" +
            "if(window.__hubObs)return;" +
            "var obs={dcl:false,load:false,errors:[],resourceErrors:[],rejections:[],scripts:[]};" +
            "window.__hubObs=obs;" +
            "function clip(value){" +
            "var text='';" +
            "try{text=String(value==null?'':value);}catch(e){return 'omitted';}" +
            "if(text.indexOf('EF')===0||text.length>160)return 'omitted';" +
            "return text;" +
            "}" +
            "document.addEventListener('DOMContentLoaded',function(){obs.dcl=true;},true);" +
            "window.addEventListener('load',function(){obs.load=true;},true);" +
            "window.addEventListener('error',function(e){" +
            "if(e instanceof ErrorEvent && e.target===window){" +
            "if(obs.errors.length<6)obs.errors.push(clip(e.message));" +
            "}else if(obs.resourceErrors.length<8){" +
            "obs.resourceErrors.push(clip(e&&e.target&&e.target.tagName||'resource'));" +
            "}" +
            "},true);" +
            "window.addEventListener('unhandledrejection',function(e){" +
            "if(obs.rejections.length>=4)return;" +
            "obs.rejections.push(clip(e&&e.reason));" +
            "});" +
            "function watch(node){" +
            "if(!node||!node.tagName)return;" +
            "var tag=String(node.tagName).toLowerCase();" +
            "if(tag!=='script'&&tag!=='link')return;" +
            "var src='';" +
            "try{src=String(node.src||node.href||'inline').slice(0,160);}catch(e){}" +
            "var row={src:src,tag:tag,type:String(node.type||''),async:!!node.async,defer:!!node.defer,outcome:'seen'};" +
            "obs.scripts.push(row);" +
            "if(obs.scripts.length>8)obs.scripts.shift();" +
            "node.addEventListener('load',function(){row.outcome='load';});" +
            "node.addEventListener('error',function(){row.outcome='error';});" +
            "}" +
            "try{" +
            "var mo=new MutationObserver(function(records){" +
            "for(var i=0;i<records.length;i++){" +
            "var nodes=records[i].addedNodes;" +
            "for(var j=0;j<nodes.length;j++)watch(nodes[j]);" +
            "}" +
            "});" +
            "mo.observe(document.documentElement||document,{childList:true,subtree:true});" +
            "}catch(e){}" +
            "})();"
    }

    val PROBE: String =
        "(function(){" +
            " try {" +
            " var marker='';" +
            " try { marker=String(window.__hubStorageBootstrap||''); } catch (e) { marker='error'; }" +
            " var href=''; try { href=String(location.href||''); } catch (e) {}" +
            " var title=''; try { title=String(document.title||'').slice(0,80); } catch (e) {}" +
            " var ready=''; try { ready=String(document.readyState||''); } catch (e) {}" +
            " var nav=window.__hubNav||{};" +
            " var obs=window.__hubObs||{};" +
            " var computing=false;" +
            " var nodes=document.body?document.body.querySelectorAll('div'):[];" +
            " for (var i=0;i<nodes.length && i<400;i++) {" +
            " var text=(nodes[i].innerText||'').replace(/\\s+/g,' ').trim();" +
            " if (text.length>24) continue;" +
            " if (text!=='Computing' && text!=='Computing Paused' && text.indexOf('Computing ')!==0) continue;" +
            " var rect=nodes[i].getBoundingClientRect();" +
            " if (rect.width>1 && rect.height>1) { computing=true; break; }" +
            " }" +
            " var children=document.body?document.body.childElementCount:0;" +
            " var prefix=false;" +
            " try { prefix=typeof window.localstorageNameHTML==='string' && window.localstorageNameHTML.length>0; } catch (e) {}" +
            " var button=false;" +
            " try { var b=document.getElementById('settings_button'); button=!!(b&&b.getBoundingClientRect().width>1); } catch (e) {}" +
            " var render=0;" +
            " try {" +
            " var drawn=document.querySelectorAll('canvas, [role=\"cell\"], .pixelated');" +
            " for (var r=0;r<drawn.length && r<40;r++) {" +
            " var box=drawn[r].getBoundingClientRect();" +
            " if (box.width>1 && box.height>1) render++;" +
            " }" +
            " } catch (e) {}" +
            " var visibility='';" +
            " try { visibility=String(document.visibilityState||''); } catch (e) {}" +
            " var timing={};" +
            " try {" +
            " var entry=performance.getEntriesByType('navigation')[0];" +
            " if (entry) timing={" +
            " responseEnd:Math.round(entry.responseEnd||0)," +
            " domInteractive:Math.round(entry.domInteractive||0)," +
            " domComplete:Math.round(entry.domComplete||0)," +
            " loadEventEnd:Math.round(entry.loadEventEnd||0)," +
            " transfer:entry.transferSize||0" +
            " };" +
            " } catch (e) {}" +
            " var resources=[];" +
            " try {" +
            " var list=performance.getEntriesByType('resource')||[];" +
            " for (var k=0;k<list.length && resources.length<8;k++) {" +
            " var item=list[k];" +
            " var name=String(item.name||'');" +
            " var kind=String(item.initiatorType||'');" +
            " var blocking=kind==='script'||kind==='link'||kind==='css'||name.indexOf('.js')>=0||name.indexOf('.css')>=0;" +
            " if (!blocking) continue;" +
            " resources.push({name:name.slice(0,160),kind:kind,start:Math.round(item.startTime||0)," +
            " responseStart:Math.round(item.responseStart||0),responseEnd:Math.round(item.responseEnd||0)," +
            " duration:Math.round(item.duration||0),transfer:item.transferSize||0," +
            " encoded:item.encodedBodySize||0,decoded:item.decodedBodySize||0,status:item.responseStatus||0," +
            " delivery:String(item.deliveryType||'')});" +
            " }" +
            " } catch (e) {}" +
            " return JSON.stringify({marker:marker,href:href,title:title,ready:ready,computing:computing," +
            " children:children,navId:nav.id||0,token:String(nav.token||''),visibility:visibility," +
            " prefix:prefix,button:button,render:render,dcl:!!obs.dcl,load:!!obs.load," +
            " errors:obs.errors||[],resourceErrors:obs.resourceErrors||[]," +
            " rejections:obs.rejections||[],scripts:obs.scripts||[]," +
            " timing:timing,resources:resources});" +
            " } catch (e) { return JSON.stringify({error:'unavailable'}); }" +
            "})()"

    val IDENTITY: String =
        "(function(){try{var nav=window.__hubNav||{};" +
            "return JSON.stringify({id:nav.id||0,token:String(nav.token||'')});" +
            "}catch(e){return JSON.stringify({id:0,token:''});}})()"

    fun classify(
        raw: String?,
        gameUrl: String,
        timedOut: Boolean,
        committed: Boolean = false,
    ): NavigationObservation {
        if (timedOut) return NavigationObservation.JAVASCRIPT_TIMED_OUT
        if (raw.isNullOrBlank()) return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        }
        if (json.optString("error") == "unavailable") return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        if (json.optBoolean("computing")) return NavigationObservation.NATIVE_OFFLINE_COMPUTING
        val marker = json.optString("marker")
        val href = json.optString("href")
        if (StorageBootstrap.markerConfirms(marker) || StorageBootstrap.isBootstrapUrl(href)) {
            return NavigationObservation.BOOTSTRAP_VISIBLE
        }
        if (href.isBlank() || href == "about:blank") return NavigationObservation.NAVIGATION_PENDING
        val ready = json.optString("ready")
        val onGame = gameUrl.isNotBlank() &&
            StorageBootstrap.navigationUrlKey(href) == StorageBootstrap.navigationUrlKey(gameUrl)
        if (onGame && (ready == "interactive" || ready == "complete")) {
            return NavigationObservation.GAME_LOADED_NOT_READY
        }
        if (onGame && committed) return NavigationObservation.DOCUMENT_LOADING
        return NavigationObservation.NAVIGATION_PENDING
    }

    fun milestone(raw: String?): String {
        val json = parse(raw) ?: return ""
        return listOf(
            json.optString("ready"),
            json.optBoolean("prefix"),
            json.optBoolean("button"),
            json.optInt("render"),
            json.optBoolean("computing"),
            json.optInt("children"),
            json.optBoolean("dcl"),
            json.optBoolean("load"),
            scriptOutcomes(json),
        ).joinToString("|")
    }

    /** Execution-error evidence, not a readiness verdict. Resource failures are diagnostic only. */
    fun scriptFailed(raw: String?): Boolean {
        val json = parse(raw) ?: return false
        if (json.optBoolean("computing") || json.optBoolean("button") || json.optInt("render") > 0) return false
        return listOf("errors", "rejections").any { key ->
            val messages = json.optJSONArray(key)
            messages != null && (0 until messages.length()).any { index ->
                val message = messages.optString(index).trim()
                message.isNotEmpty() && message != "omitted"
            }
        }
    }

    fun summarise(
        raw: String?,
        evalMs: Long,
        callback: String,
        committed: Boolean,
    ): String {
        val json = parse(raw)
        if (json == null) {
            return "probe evalMs=$evalMs callback=$callback committed=$committed raw=unavailable"
        }
        val href = json.optString("href")
        val where = when {
            StorageBootstrap.isBootstrapUrl(href) -> "bootstrap"
            href.isBlank() -> "blank"
            else -> href.substringBefore('?').take(80)
        }
        return "probe evalMs=$evalMs callback=$callback committed=$committed " +
            "ready=${json.optString("ready")} href=$where title=${json.optString("title").take(40)} " +
            "prefix=${json.optBoolean("prefix")} button=${json.optBoolean("button")} " +
            "render=${json.optInt("render")} children=${json.optInt("children")} " +
            "vis=${json.optString("visibility")} dcl=${json.optBoolean("dcl")} load=${json.optBoolean("load")} " +
            "navId=${json.optLong("navId")} scripts=${scriptOutcomes(json)} " +
            "errors=${json.optJSONArray("errors")?.length() ?: 0} " +
            "resourceErrors=${json.optJSONArray("resourceErrors")?.length() ?: 0} " +
            "rejections=${json.optJSONArray("rejections")?.length() ?: 0} " +
            "resources=${resourceBrief(json.optJSONArray("resources"))} " +
            "timing=${json.optJSONObject("timing")?.toString()?.take(120) ?: "none"}"
    }

    fun statusText(observation: NavigationObservation): String = when (observation) {
        NavigationObservation.BOOTSTRAP_VISIBLE -> "Reading the saved game."
        NavigationObservation.NAVIGATION_PENDING -> "Loading the game."
        NavigationObservation.DOCUMENT_LOADING -> "The game page is loading."
        NavigationObservation.GAME_LOADED_NOT_READY -> "The game loaded and is not ready yet."
        NavigationObservation.JAVASCRIPT_UNAVAILABLE -> "JavaScript is not available yet."
        NavigationObservation.JAVASCRIPT_TIMED_OUT -> "JavaScript did not answer. Checking again."
        NavigationObservation.NATIVE_OFFLINE_COMPUTING -> "The game is computing offline progress."
        NavigationObservation.RENDERER_FAILED -> "The page renderer stopped."
        NavigationObservation.PLAYABLE -> "The game is ready."
    }

    fun failureNote(observation: NavigationObservation, scriptFailed: Boolean = false): String {
        if (scriptFailed &&
            observation != NavigationObservation.PLAYABLE &&
            observation != NavigationObservation.NATIVE_OFFLINE_COMPUTING
        ) {
            return "The game did not become ready after a JavaScript error. The save was not changed."
        }
        return when (observation) {
            NavigationObservation.GAME_LOADED_NOT_READY ->
                "The game loaded but did not become ready. The page was not reloaded."
            NavigationObservation.DOCUMENT_LOADING ->
                "The game page stopped making progress. The save was not changed."
            NavigationObservation.JAVASCRIPT_TIMED_OUT, NavigationObservation.JAVASCRIPT_UNAVAILABLE ->
                "JavaScript did not answer after the page was requested. The save was not changed."
            NavigationObservation.NATIVE_OFFLINE_COMPUTING ->
                "The game is still computing offline progress. The page was not reloaded."
            NavigationObservation.RENDERER_FAILED ->
                "The page renderer stopped. The save was not changed."
            NavigationObservation.BOOTSTRAP_VISIBLE, NavigationObservation.NAVIGATION_PENDING ->
                "The game page did not finish loading. The save was not changed."
            NavigationObservation.PLAYABLE ->
                "The game is ready."
        }
    }

    fun canReload(observation: NavigationObservation): Boolean = when (observation) {
        NavigationObservation.BOOTSTRAP_VISIBLE,
        NavigationObservation.NAVIGATION_PENDING,
        NavigationObservation.JAVASCRIPT_UNAVAILABLE,
        NavigationObservation.JAVASCRIPT_TIMED_OUT,
        -> true
        else -> false
    }

    private fun parse(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            null
        }
    }

    private fun scriptOutcomes(json: JSONObject): String {
        val scripts = json.optJSONArray("scripts") ?: return "none"
        if (scripts.length() == 0) return "none"
        return buildString {
            for (index in 0 until scripts.length()) {
                val row = scripts.optJSONObject(index) ?: continue
                if (isNotEmpty()) append(',')
                append(row.optString("outcome"))
                val mode = when {
                    row.optBoolean("async") -> "async"
                    row.optBoolean("defer") -> "defer"
                    row.optString("tag") == "link" -> "sheet"
                    else -> "blocking"
                }
                append(':')
                append(mode)
            }
        }.ifEmpty { "none" }
    }

    private fun resourceBrief(resources: JSONArray?): String {
        if (resources == null || resources.length() == 0) return "none"
        return buildString {
            for (index in 0 until resources.length()) {
                val row = resources.optJSONObject(index) ?: continue
                if (isNotEmpty()) append(';')
                val name = row.optString("name").substringAfterLast('/').take(48)
                append(name)
                append(" kind=")
                append(row.optString("kind").ifBlank { "script" })
                append(" status=")
                append(row.optInt("status"))
                append(" start=")
                append(row.optInt("start"))
                append(" responseStart=")
                append(row.optInt("responseStart"))
                append(" responseEnd=")
                append(row.optInt("responseEnd"))
                append(" duration=")
                append(row.optInt("duration"))
                append(" transfer=")
                append(row.optInt("transfer"))
                append(" encoded=")
                append(row.optInt("encoded"))
                append(" decoded=")
                append(row.optInt("decoded"))
                val delivery = row.optString("delivery")
                if (delivery.isNotBlank()) {
                    append(" delivery=")
                    append(delivery)
                }
            }
        }.take(700)
    }
}

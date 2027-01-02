package com.example.hub.games

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Silicon Beryllium Deus native save. Progress lives in IndexedDB `sibede`.
 * The portable file is `sibede-save` JSON, optionally gzip-compressed.
 * Hub stores the unpacked JSON so gzip timestamps cannot churn comparison.
 */
object SiliconBerylliumDeusSave {
    const val GAME_ID = "silicon-beryllium-deus"
    const val LAUNCH_URL = "https://demonin.com/games/siliconBerylliumDeus/"
    const val ORIGIN = "https://demonin.com"
    const val DB_NAME = "sibede"
    const val DB_VERSION = 1
    const val PRIMARY = "sibede"
    const val SETTINGS = "sibede.settings"
    const val FORMAT = "sibede-save"
    const val SAVE_VERSION = 1
    const val OBSERVED_SCHEMA = 7
    const val STORAGE_KEY = PRIMARY

    fun acceptable(payload: String?): Boolean = parse(payload) != null

    fun parse(payload: String?): Parsed? {
        if (payload.isNullOrBlank()) return null
        val json = try {
            JSONObject(payload)
        } catch (_: Exception) {
            return null
        }
        if (json.optString("format") != FORMAT) return null
        val version = json.optInt("version", -1)
        val schema = json.optInt("schema", -1)
        if (version < 1 || schema < 1) return null
        val meta = json.optJSONObject("meta") ?: return null
        if (!meta.has("seed") || meta.isNull("seed")) return null
        val seed = meta.optDouble("seed", Double.NaN)
        if (!seed.isFinite()) return null
        val records = json.optJSONArray("records") ?: return null
        for (index in 0 until records.length()) {
            val record = records.optJSONObject(index) ?: return null
            if (!record.has("key")) return null
        }
        return Parsed(
            version = version,
            schema = schema,
            seed = seed,
            mined = meta.optDouble("mined", 0.0),
            stage = meta.optInt("stage", 0),
            introSeen = meta.optBoolean("introSeen", false),
            recordCount = records.length(),
            newerThanObserved = version > SAVE_VERSION || schema > OBSERVED_SCHEMA,
        )
    }

    fun fresh(parsed: Parsed): Boolean =
        parsed.mined <= 0.0 && parsed.stage <= 0 && parsed.recordCount == 0 && !parsed.introSeen

    fun encodeExport(unpackedJson: String): ByteArray {
        val bytes = unpackedJson.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip -> gzip.write(bytes) }
        return out.toByteArray()
    }

    fun decodeExport(bytes: ByteArray): String? {
        val jsonBytes = if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            try {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
            } catch (_: Exception) {
                return null
            }
        } else {
            bytes
        }
        val text = jsonBytes.toString(Charsets.UTF_8)
        return text.takeIf { acceptable(it) }
    }

    fun decodeExportText(text: String): String? {
        if (acceptable(text)) return text
        val decoded = try {
            java.util.Base64.getDecoder().decode(text)
        } catch (_: Exception) {
            return null
        }
        return decodeExport(decoded)
    }

    data class Parsed(
        val version: Int,
        val schema: Int,
        val seed: Double,
        val mined: Double,
        val stage: Int,
        val introSeen: Boolean,
        val recordCount: Int,
        val newerThanObserved: Boolean,
    )

    /**
     * Shared IndexedDB snapshot and restore helpers. Safe to evaluate more
     * than once. Does not load the game.
     */
    const val JS_LIB =
        "if(!window.__hubSbdLib){window.__hubSbdLib=true;" +
            "window.__hubSbdReq=function(r){return new Promise(function(ok,bad){r.onsuccess=function(){ok(r.result);};r.onerror=function(){bad(r.error);};});};" +
            "window.__hubSbdTx=function(t){return new Promise(function(ok,bad){t.oncomplete=function(){ok();};t.onerror=function(){bad(t.error);};t.onabort=function(){bad(t.error);};});};" +
            "window.__hubSbdBytes=function(v){if(!v)return null;if(v instanceof ArrayBuffer)return new Uint8Array(v);if(ArrayBuffer.isView(v))return new Uint8Array(v.buffer,v.byteOffset,v.byteLength);return null;};" +
            "window.__hubSbdB64=function(v){var b=window.__hubSbdBytes(v);if(!b)return null;var t='';for(var i=0;i<b.length;i++)t+=String.fromCharCode(b[i]);return btoa(t);};" +
            "window.__hubSbdFromB64=function(t){var d=atob(t);var b=new Uint8Array(d.length);for(var i=0;i<d.length;i++)b[i]=d.charCodeAt(i);return b;};" +
            "window.__hubSbdEncodeRecord=function(record){var edits=null;if(record.edits){edits={idx:window.__hubSbdB64(record.edits.idx),pal:(record.edits.pal||[]).slice(),mat:window.__hubSbdB64(record.edits.mat)};}return {key:record.key,edits:edits,explored:record.explored?window.__hubSbdB64(record.explored):null};};" +
            "window.__hubSbdDecodeRecord=function(record){var edits=null;if(record.edits){var idx=window.__hubSbdFromB64(record.edits.idx);var mat=window.__hubSbdFromB64(record.edits.mat);edits={idx:new Uint16Array(idx.buffer),pal:(record.edits.pal||[]).slice(),mat:new Uint16Array(mat.buffer)};}return {key:record.key,edits:edits,explored:record.explored?window.__hubSbdFromB64(record.explored):null};};" +
            "window.__hubSbdOpen=function(create){return new Promise(function(ok,bad){" +
            " var start=function(){var req=indexedDB.open('sibede',1);" +
            " req.onupgradeneeded=function(){var db=req.result;if(!db.objectStoreNames.contains('meta'))db.createObjectStore('meta');if(!db.objectStoreNames.contains('chunks'))db.createObjectStore('chunks',{keyPath:'key'});};" +
            " req.onsuccess=function(){ok(req.result);};req.onerror=function(){bad(req.error);};};" +
            " if(create){start();return;}" +
            " if(indexedDB.databases){indexedDB.databases().then(function(list){var found=false;for(var i=0;i<(list||[]).length;i++){if(list[i]&&list[i].name==='sibede')found=true;}if(!found){ok(null);return;}start();}).catch(function(){start();});}" +
            " else start();" +
            "});};" +
            "window.__hubSbdSnapshot=async function(){" +
            " var db=await window.__hubSbdOpen(false);" +
            " var settings=null;try{settings=localStorage.getItem('sibede.settings');}catch(e){}" +
            " if(!db){return {empty:true,settings:settings};}" +
            " try{" +
            "  var tx=db.transaction(['meta','chunks'],'readonly');" +
            "  var meta=await window.__hubSbdReq(tx.objectStore('meta').get('main'));" +
            "  var records=await window.__hubSbdReq(tx.objectStore('chunks').getAll());" +
            "  await window.__hubSbdTx(tx);" +
            "  db.close();" +
            "  if(!meta){return {empty:true,settings:settings};}" +
            "  var packed={format:'sibede-save',version:1,schema:meta.schema||7,meta:meta,records:(records||[]).map(window.__hubSbdEncodeRecord)};" +
            "  return {empty:false,save:JSON.stringify(packed),settings:settings};" +
            " }catch(e){try{db.close();}catch(x){} throw e;}" +
            "};" +
            "window.__hubSbdEnvelope=function(snap){" +
            " if(!snap||snap.empty){" +
            "  if(snap&&snap.settings!=null)return JSON.stringify({hubEnvelope:1,entries:[{name:'sibede'},{name:'sibede.settings',value:snap.settings}]});" +
            "  return 'empty';" +
            " }" +
            " var entries=[{name:'sibede',value:snap.save}];" +
            " if(snap.settings==null)entries.push({name:'sibede.settings'});" +
            " else entries.push({name:'sibede.settings',value:snap.settings});" +
            " return JSON.stringify({hubEnvelope:1,entries:entries});" +
            "};" +
            "window.__hubSbdWrite=async function(payload){" +
            " var envelope=JSON.parse(payload);" +
            " var saveText=null,settings=undefined,haveSettings=false,removeSave=false;" +
            " var entries=envelope.entries||[];" +
            " for(var i=0;i<entries.length;i++){" +
            "  var entry=entries[i];" +
            "  if(entry.name==='sibede'){if(!Object.prototype.hasOwnProperty.call(entry,'value'))removeSave=true;else saveText=entry.value;}" +
            "  if(entry.name==='sibede.settings'){haveSettings=true;if(!Object.prototype.hasOwnProperty.call(entry,'value'))settings=null;else settings=entry.value;}" +
            " }" +
            " if(haveSettings){try{if(settings==null)localStorage.removeItem('sibede.settings');else localStorage.setItem('sibede.settings',settings);}catch(e){}}" +
            " var db=await window.__hubSbdOpen(true);" +
            " var tx=db.transaction(['meta','chunks'],'readwrite');" +
            " tx.objectStore('chunks').clear();" +
            " tx.objectStore('meta').clear();" +
            " if(!removeSave&&saveText){" +
            "  var parsed=JSON.parse(saveText);" +
            "  tx.objectStore('meta').put(parsed.meta,'main');" +
            "  var records=parsed.records||[];" +
            "  for(var r=0;r<records.length;r++)tx.objectStore('chunks').put(window.__hubSbdDecodeRecord(records[r]));" +
            " }" +
            " await window.__hubSbdTx(tx);" +
            " db.close();" +
            "};" +
            "}"

    const val JS_PEEK_START =
        "(function(){ try {" +
            JS_LIB +
            " if (window.__hubStorageBootstrap) {" +
            "  return window.__hubSbdPeekResult != null ? String(window.__hubSbdPeekResult) : 'pending';" +
            " }" +
            " window.__hubSbdPeekResult = null;" +
            " window.__hubSbdPeekPending = true;" +
            " window.__hubSbdSnapshot().then(function(snap){" +
            "  window.__hubSbdPeekResult = window.__hubSbdEnvelope(snap);" +
            "  window.__hubSbdPeekPending = false;" +
            " }).catch(function(){ window.__hubSbdPeekResult = 'failed'; window.__hubSbdPeekPending = false; });" +
            " return 'pending';" +
            "} catch (e) { return 'failed'; } })()"

    const val JS_PEEK_STATUS =
        "(function(){ try { return window.__hubSbdPeekResult != null ? String(window.__hubSbdPeekResult) : 'pending'; } catch (e) { return 'failed'; } })()"

    fun bootstrapScript(phasePeek: Boolean, marker: String, payload: String?): String {
        val quoted = if (payload == null) "null" else JSONObject.quote(payload)
        val work = if (phasePeek) {
            "var snap=await window.__hubSbdSnapshot(); window.__hubSbdPeekResult=window.__hubSbdEnvelope(snap);"
        } else {
            "if($quoted==null){throw new Error('missing');} await window.__hubSbdWrite($quoted);" +
                "var snap=await window.__hubSbdSnapshot(); window.__hubSbdPeekResult=window.__hubSbdEnvelope(snap);"
        }
        return "window.__hubStorageBootstrap='pending';" +
            JS_LIB +
            "(async function(){ try { $work window.__hubStorageBootstrap='$marker'; }" +
            " catch (e) { window.__hubStorageBootstrap='error'; } })();"
    }
}

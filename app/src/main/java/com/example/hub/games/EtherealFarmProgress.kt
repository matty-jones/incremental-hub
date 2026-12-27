package com.example.hub.games

import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Order for Ethereal Farm saves.
 *
 * The header ticks code is only a log bucket of `g_numticks`. Exact order uses
 * `g_starttime` as identity and `g_numticks` plus `g_runtime` as advancement
 * when a fingerprint-bound sidecar is present. Tree level and plants can fall,
 * so they are not an order. A same-bucket pair with no exact counters is
 * unavailable, not equal and not a failed restore. Hub does not decode the
 * LZ77 body and does not run a second simulation.
 */
internal object EtherealFarmProgress {
    const val KEY = "ef_hub_progress"
    private val RUNTIME_EPSILON = BigDecimal("0.001")
    private val ONE = BigDecimal.ONE

    enum class Relation {
        AHEAD,
        BEHIND,
        SAME,
        DIFFERENT,
        CONTRADICTION,
        UNAVAILABLE,
        INVALID,
    }

    data class Record(
        val valid: Boolean,
        val ticksCode: Int,
        val start: BigDecimal?,
        val ticks: BigInteger?,
        val runtime: BigDecimal?,
        val tree: BigDecimal?,
        val tree2: BigDecimal?,
        val planted: BigDecimal?,
        val resets: BigDecimal?,
        val paused: Boolean?,
    ) {
        val measured: Boolean
            get() = valid && ticks != null && start != null && start > BigDecimal.ZERO
    }

    fun ticksCode(ticks: BigInteger): Int {
        if (ticks.signum() < 0) return -1
        val shifted = ticks.divide(BigInteger.valueOf(100)).add(BigInteger.ONE)
        return (shifted.bitLength() - 1).coerceIn(0, 63)
    }

    fun record(payload: String?): Record {
        if (payload.isNullOrBlank()) return invalid()
        if (SaveEnvelope.looksLikeEnvelope(payload) && !backupsAcceptable(payload)) return invalid()
        val source = primaryOf(payload) ?: undoOf(payload) ?: return invalid()
        val header = EtherealFarmSave.header(source) ?: return invalid()
        val progress = progressOf(payload, source)
        val exactTicks = progress?.let { parseTicks(it.optString("ticks", "")) }
            ?.takeIf { ticksCode(it) == header.ticksCode }
        val sidecar = if (exactTicks != null) progress else null
        return Record(
            valid = true,
            ticksCode = header.ticksCode,
            start = sidecar?.let { parseDecimal(it.optString("start", "")) },
            ticks = if (sidecar != null) exactTicks else null,
            runtime = sidecar?.let { parseDecimal(it.optString("runtime", "")) },
            tree = sidecar?.let { parseDecimal(it.optString("tree", "")) },
            tree2 = sidecar?.let { parseDecimal(it.optString("tree2", "")) },
            planted = sidecar?.let { parseDecimal(it.optString("planted", "")) },
            resets = sidecar?.let { parseDecimal(it.optString("resets", "")) },
            paused = if (sidecar != null && sidecar.has("paused")) sidecar.optBoolean("paused") else null,
        )
    }

    fun describe(payload: String?): String? {
        val seen = record(payload)
        if (!seen.measured) return null
        return "gameTicks=${seen.ticks} runtime=${seen.runtime} tree=${seen.tree} " +
            "ethereal=${seen.tree2} planted=${seen.planted} identity=${seen.start}"
    }

    fun compare(livePayload: String?, storedPayload: String?): SaveComparison {
        if (livePayload != null && livePayload == storedPayload) return SaveComparison.MATCH
        val live = record(livePayload)
        val stored = record(storedPayload)
        if (!stored.valid && storedPayload.isNullOrBlank()) return SaveComparison.NO_SNAPSHOT
        if (!live.valid && livePayload.isNullOrBlank()) return SaveComparison.LIVE_MISSING
        if (!live.valid || !stored.valid) return SaveComparison.INCONCLUSIVE
        return when (order(live, stored)) {
            Relation.AHEAD -> SaveComparison.LIVE_AHEAD
            Relation.BEHIND -> SaveComparison.LIVE_BEHIND
            Relation.SAME -> SaveComparison.MATCH
            else -> SaveComparison.INCONCLUSIVE
        }
    }

    fun classify(candidate: String?, reference: String?): ProgressionClass {
        val next = record(candidate)
        if (!next.valid) return ProgressionClass.INVALID
        if (reference.isNullOrBlank()) return ProgressionClass.ADVANCED
        val previous = record(reference)
        if (!previous.valid) return ProgressionClass.INCOMPARABLE
        if (candidate == reference) return ProgressionClass.EQUAL
        return when (order(next, previous)) {
            Relation.AHEAD -> ProgressionClass.ADVANCED
            Relation.BEHIND -> ProgressionClass.REGRESSED
            Relation.SAME -> ProgressionClass.EQUAL
            Relation.DIFFERENT, Relation.CONTRADICTION -> ProgressionClass.INCOMPARABLE
            Relation.UNAVAILABLE, Relation.INVALID -> ProgressionClass.UNORDERED
        }
    }

    /**
     * Ordinary resume evidence. Unavailable counters are not a failed load.
     * [REJECTED] only for positive failed-load evidence against a progressed
     * checkpoint: empty boot storage, a missing primary, a fresh header, or
     * the game's own loading-failed UI.
     */
    fun nativeLoad(
        intendedPayload: String?,
        bootSeen: Boolean,
        hadPrimary: Boolean?,
        currentPrimary: String?,
        loadingFailed: Boolean,
    ): RuntimeDecision {
        val intendedPrimary = primaryOf(intendedPayload) ?: undoOf(intendedPayload)
        val expected = describe(intendedPayload) ?: headerLabel(intendedPayload)
        if (intendedPrimary == null) {
            return RuntimeDecision(RuntimeVerdict.ACCEPTED, "fresh-game", "none", currentLabel(currentPrimary), false, "")
        }
        if (loadingFailed) {
            return RuntimeDecision(
                RuntimeVerdict.REJECTED,
                "loading-failed",
                expected,
                currentLabel(currentPrimary),
                false,
                "loadingFailed=true",
            )
        }
        val intended = record(intendedPayload)
        val progressed = intended.valid && (intended.ticksCode > 0 || intended.measured)
        if (bootSeen && hadPrimary == false && progressed) {
            return RuntimeDecision(
                RuntimeVerdict.REJECTED,
                "empty-boot",
                expected,
                "absent",
                false,
                "hadPrimary=false",
            )
        }
        if (currentPrimary.isNullOrBlank()) {
            if (progressed) {
                return RuntimeDecision(
                    RuntimeVerdict.REJECTED,
                    "missing-primary",
                    expected,
                    "absent",
                    false,
                    "",
                )
            }
            return RuntimeDecision(RuntimeVerdict.ACCEPTED, "no-primary", expected, "absent", false, "")
        }
        val live = record(currentPrimary)
        if (progressed && live.valid && live.ticksCode == 0 && !live.measured) {
            return RuntimeDecision(
                RuntimeVerdict.REJECTED,
                "fresh-primary",
                expected,
                currentLabel(currentPrimary),
                false,
                "",
            )
        }
        return RuntimeDecision(
            RuntimeVerdict.ACCEPTED,
            "storage",
            expected,
            currentLabel(currentPrimary),
            false,
            "ticks=${live.ticksCode}",
        )
    }

    internal fun intendedPrimary(payload: String?): String? = primaryOf(payload) ?: undoOf(payload)

    private fun headerLabel(payload: String?): String {
        val primary = primaryOf(payload) ?: undoOf(payload) ?: return "none"
        val header = EtherealFarmSave.header(primary) ?: return "invalid"
        return "version=${header.version} ticks=${header.ticksCode}"
    }

    private fun currentLabel(primary: String?): String {
        if (primary.isNullOrBlank()) return "absent"
        val header = EtherealFarmSave.header(primary) ?: return "unrecognised"
        return "version=${header.version} ticks=${header.ticksCode}"
    }

    private fun order(candidate: Record, reference: Record): Relation {
        if (!candidate.valid || !reference.valid) return Relation.INVALID
        val identity = sameGame(candidate.start, reference.start)
        if (identity == false) {
            return if (isFresh(candidate) && referenceHasProgress(reference)) {
                Relation.BEHIND
            } else {
                Relation.DIFFERENT
            }
        }
        if (candidate.measured && reference.measured) {
            val ticks = candidate.ticks!!.compareTo(reference.ticks!!)
            val runtime = compareRuntime(candidate.runtime, reference.runtime)
            if (ticks > 0 && runtime < 0) {
                val drop = (reference.runtime ?: BigDecimal.ZERO)
                    .subtract(candidate.runtime ?: BigDecimal.ZERO)
                if (drop > ONE) return Relation.CONTRADICTION
                return Relation.AHEAD
            }
            if (ticks < 0 || runtime < 0) return Relation.BEHIND
            if (ticks > 0 || runtime > 0) return Relation.AHEAD
            return Relation.SAME
        }
        if (isFresh(candidate) && referenceHasProgress(reference)) return Relation.BEHIND
        val candidateCode = candidate.ticks?.let(::ticksCode) ?: candidate.ticksCode
        val referenceCode = reference.ticks?.let(::ticksCode) ?: reference.ticksCode
        if (candidateCode > referenceCode) return Relation.AHEAD
        if (candidateCode < referenceCode) return Relation.BEHIND
        if (candidate.measured && !reference.measured && !isFresh(candidate)) return Relation.SAME
        return Relation.UNAVAILABLE
    }

    private fun referenceHasProgress(record: Record): Boolean {
        if (!record.valid) return false
        if (record.ticks != null && record.ticks.signum() > 0) return true
        if (record.ticksCode > 0) return true
        if (record.measured && !isFresh(record)) return true
        return !record.measured
    }

    private fun isFresh(record: Record): Boolean {
        if (!record.measured || record.ticks != BigInteger.ZERO) return false
        return listOf(record.tree, record.tree2, record.planted, record.resets).all { value ->
            value == null || value.compareTo(BigDecimal.ZERO) == 0
        }
    }

    private fun sameGame(left: BigDecimal?, right: BigDecimal?): Boolean? {
        if (left == null || right == null) return null
        if (left <= BigDecimal.ZERO || right <= BigDecimal.ZERO) return null
        return left.subtract(right).abs() <= ONE
    }

    private fun compareRuntime(left: BigDecimal?, right: BigDecimal?): Int {
        if (left == null || right == null) return 0
        val delta = left.subtract(right)
        if (delta.abs() <= RUNTIME_EPSILON) return 0
        return delta.signum()
    }

    private fun invalid() = Record(
        valid = false,
        ticksCode = 0,
        start = null,
        ticks = null,
        runtime = null,
        tree = null,
        tree2 = null,
        planted = null,
        resets = null,
        paused = null,
    )

    private fun primaryOf(payload: String?): String? = entry(payload, EtherealFarmSave.PRIMARY)

    private fun undoOf(payload: String?): String? = entry(payload, EtherealFarmSave.UNDO)

    private fun entry(payload: String?, name: String): String? {
        if (payload.isNullOrBlank()) return null
        if (!SaveEnvelope.looksLikeEnvelope(payload)) {
            return payload.takeIf { name == EtherealFarmSave.PRIMARY && EtherealFarmSave.acceptable(it) }
        }
        val entries = try {
            JSONObject(payload).optJSONArray("entries")
        } catch (_: Exception) {
            null
        } ?: return null
        for (index in 0 until entries.length()) {
            val item = entries.optJSONObject(index) ?: continue
            if (item.optString("name") != name || !item.has("value")) continue
            val value = item.optString("value")
            if (value.isNotEmpty()) return value
        }
        return null
    }

    /**
     * Exact counters are used only when version 2 names the SHA-256 of [primary].
     * A version 1 sidecar, a missing sidecar, or a different fingerprint is ignored.
     * That is not corruption and the key is left in place.
     */
    private fun progressOf(payload: String?, primary: String?): JSONObject? {
        if (primary.isNullOrBlank()) return null
        val raw = entry(payload, KEY) ?: return null
        return try {
            val json = JSONObject(raw)
            if (json.optInt("v") != 2) return null
            val fingerprint = json.optString("sha256")
            if (fingerprint.isBlank() || fingerprint != PayloadDigest.sha256(primary)) return null
            json
        } catch (_: Exception) {
            null
        }
    }

    private fun backupsAcceptable(payload: String): Boolean {
        for (name in EtherealFarmSave.BACKUPS) {
            val value = entry(payload, name) ?: continue
            if (!EtherealFarmSave.acceptable(value)) return false
        }
        return true
    }

    private fun parseTicks(raw: String): BigInteger? {
        if (raw.isBlank() || raw.any { it == 'e' || it == 'E' || it == '.' }) return null
        return raw.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 }
    }

    private fun parseDecimal(raw: String): BigDecimal? {
        if (raw.isBlank()) return null
        return try {
            BigDecimal(raw).takeIf { it.signum() >= 0 }
        } catch (_: Exception) {
            null
        }
    }
}

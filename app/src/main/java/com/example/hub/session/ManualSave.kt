package com.example.hub.session

/**
 * Result of the menu Save action. [SAVED] is published only after the capture
 * has been validated and the active snapshot has been replaced.
 */
data class ManualSaveNotice(
    val id: Long,
    val outcome: ManualSaveOutcome,
    val message: String,
)

/**
 * Confirmation for storing the current profile save even when ordinary capture
 * would refuse it. The payload is read again on confirm and is not kept here.
 */
data class ForceSavePrompt(
    val gameId: String,
    val profileName: String,
    val liveDetail: String,
    val liveHash: String,
    val storedDetail: String,
    val storedHash: String,
    val ahead: Boolean,
    val relation: String,
)

enum class ManualSaveOutcome {
    SAVED,
    QUARANTINED,
    REJECTED,
    FAILED,
    DEFERRED,
    BUSY,
}

const val MANUAL_SAVE_SUCCESS = "Game saved"

fun manualSaveMessage(outcome: ManualSaveOutcome, detail: String? = null): String {
    val text = detail?.trim().orEmpty()
    return when (outcome) {
        ManualSaveOutcome.SAVED -> text.ifEmpty { MANUAL_SAVE_SUCCESS }
        ManualSaveOutcome.QUARANTINED ->
            if (text.isEmpty()) {
                "Save quarantined. The previous verified save was kept."
            } else {
                "Save quarantined. $text"
            }
        ManualSaveOutcome.REJECTED ->
            if (text.isEmpty()) {
                "Save rejected. The previous verified save was kept."
            } else {
                "Save rejected. $text"
            }
        ManualSaveOutcome.DEFERRED ->
            text.ifEmpty { "Save was deferred. Last good snapshot was kept." }
        ManualSaveOutcome.BUSY ->
            text.ifEmpty { "Save already in progress." }
        ManualSaveOutcome.FAILED ->
            text.ifEmpty { "Save failed. Last good snapshot was kept." }
    }
}

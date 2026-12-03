package com.vyra.eyetransfer.ui.transfer

import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.transfer.PhotoRole
import com.vyra.eyetransfer.data.transfer.TransferError
import com.vyra.eyetransfer.domain.transfer.TransferFailure
import com.vyra.eyetransfer.ui.UiText
import com.vyra.eyetransfer.ui.screens.AnalysisMessages

/** Clear, localized messages for every way the transfer can refuse or fail. */
object TransferMessages {
    fun forError(e: TransferError): UiText = when (e) {
        is TransferError.Detection -> UiText(
            if (e.photo == PhotoRole.REFERENCE) R.string.transfer_err_detect_reference else R.string.transfer_err_detect_target,
            listOf(AnalysisMessages.forFailure(e.reason))
        )
        is TransferError.Rejected -> UiText(forFailure(e.reason))
        is TransferError.Unreadable -> UiText(
            if (e.photo == PhotoRole.REFERENCE) R.string.transfer_err_unreadable_reference else R.string.transfer_err_unreadable_target
        )
        TransferError.OutOfMemory -> UiText(R.string.err_memory)
        TransferError.SaveFailed -> UiText(R.string.transfer_err_save)
    }

    fun forFailure(f: TransferFailure): Int = when (f) {
        TransferFailure.SAME_PHOTO -> R.string.transfer_err_same_photo
        TransferFailure.REFERENCE_EYES_CLOSED -> R.string.transfer_err_reference_closed
        TransferFailure.TARGET_EYES_CLOSED -> R.string.transfer_err_target_closed
        TransferFailure.REFERENCE_FACE_TOO_SMALL -> R.string.transfer_err_reference_small
        TransferFailure.TARGET_FACE_TOO_SMALL -> R.string.transfer_err_target_small
        TransferFailure.REFERENCE_HEAD_TURNED -> R.string.transfer_err_reference_turned
        TransferFailure.TARGET_HEAD_TURNED -> R.string.transfer_err_target_turned
        TransferFailure.INCONSISTENT_LANDMARKS -> R.string.transfer_err_inconsistent
        TransferFailure.REFERENCE_EYE_CUT_OFF -> R.string.transfer_err_cut_off
        TransferFailure.WARP_FAILED -> R.string.transfer_err_warp
    }
}

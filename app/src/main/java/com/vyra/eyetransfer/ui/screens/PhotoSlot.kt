package com.vyra.eyetransfer.ui.screens

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.data.image.LocalSourceImageRepository
import com.vyra.eyetransfer.data.storage.SourceImageStorage
import java.io.File

/**
 * The two photo roles. Each has its own storage directory, so source and target material can
 * never overwrite each other. REFERENCE keeps the milestone-1 directory ("source").
 */
enum class PhotoSlot(
    val storageDir: String,
    @StringRes val title: Int,
    @StringRes val empty: Int,
    @StringRes val select: Int,
    @StringRes val replace: Int,
    @StringRes val remove: Int,
    @StringRes val previewDescription: Int
) {
    REFERENCE(
        "source", R.string.card_reference_photo, R.string.empty_reference_photo,
        R.string.btn_select_reference_photo, R.string.btn_replace_reference_photo,
        R.string.btn_remove_reference_photo, R.string.desc_reference_preview
    ),
    TARGET(
        "target_photo", R.string.card_target_photo, R.string.empty_target_photo,
        R.string.btn_select_target_photo, R.string.btn_replace_target_photo,
        R.string.btn_remove_target_photo, R.string.desc_target_preview
    )
}

class PhotoViewModelFactory(private val app: Application, private val slot: PhotoSlot) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val storage = SourceImageStorage(File(app.filesDir, slot.storageDir))
        return SourceViewModel(app, LocalSourceImageRepository(app, storage)) as T
    }
}

class TargetVideoViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = TargetVideoViewModel(app) as T
}

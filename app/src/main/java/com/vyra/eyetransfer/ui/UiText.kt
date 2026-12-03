package com.vyra.eyetransfer.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * A message identified by a string resource. View models hold this instead of a String, so the
 * text is resolved at display time in the current interface language.
 */
data class UiText(@StringRes val id: Int, val args: List<Any> = emptyList())

/** Arguments that are themselves [UiText] are resolved first (e.g. "Reference photo: <detection error>"). */
@Composable
fun UiText.asString(): String {
    val resolved = args.map { if (it is UiText) it.asString() else it }
    return stringResource(id, *resolved.toTypedArray())
}

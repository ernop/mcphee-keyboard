package com.fuseki.mcpheekeyboard.mcphee

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Explicit typed policy describing what features are permitted on the currently focused
 * Android input field, replacing scattered `String?` disable reasons and ad-hoc privacy flags.
 */
data class FieldPolicy(
    val isPasswordField: Boolean = false,
    val isIncognitoField: Boolean = false,
    val isNumericOrCodeField: Boolean = false,
    val isUriOrEmailField: Boolean = false,
    val allowAnalysis: Boolean = true,
    val allowAutoCorrect: Boolean = true,
    val allowAutoCap: Boolean = true,
    val allowTelemetry: Boolean = true,
    val allowClipboardCapture: Boolean = true,
    val allowPrivateSnippets: Boolean = true,
    val allowAi: Boolean = true,
    val disabledReason: String? = null,
) {
    val isSensitiveField: Boolean
        get() = isPasswordField || isIncognitoField

    companion object {
        val DEFAULT = FieldPolicy()

        fun fromEditorInfo(info: EditorInfo?): FieldPolicy {
            if (info == null) return DEFAULT
            val inputType = info.inputType
            val inputClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val flags = inputType and InputType.TYPE_MASK_FLAGS

            val isPassword = (inputClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )) || (inputClass == InputType.TYPE_CLASS_NUMBER &&
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)

            val isIncognito = (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

            val isNumeric = inputClass == InputType.TYPE_CLASS_NUMBER ||
                inputClass == InputType.TYPE_CLASS_PHONE ||
                inputClass == InputType.TYPE_CLASS_DATETIME

            val isUriOrEmail = inputClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                )

            val noSuggestions = inputClass == InputType.TYPE_CLASS_TEXT &&
                (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

            val disabledReason = when {
                isPassword -> "Password field"
                isNumeric -> "Numeric field"
                isUriOrEmail -> "URL / email field"
                else -> null
            }

            return FieldPolicy(
                isPasswordField = isPassword,
                isIncognitoField = isIncognito,
                isNumericOrCodeField = isNumeric,
                isUriOrEmailField = isUriOrEmail,
                allowAnalysis = !isPassword && !isNumeric && !isUriOrEmail,
                allowAutoCorrect = !isPassword && !isNumeric && !isUriOrEmail && !noSuggestions,
                allowAutoCap = !isPassword && !isNumeric && !isUriOrEmail,
                allowTelemetry = !isPassword && !isIncognito,
                allowClipboardCapture = !isPassword && !isIncognito,
                allowPrivateSnippets = !isPassword && !isIncognito,
                allowAi = !isPassword && !isIncognito,
                disabledReason = disabledReason,
            )
        }
    }
}

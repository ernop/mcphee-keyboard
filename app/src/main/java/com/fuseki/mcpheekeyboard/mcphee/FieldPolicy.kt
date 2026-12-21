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
    val appRequestedNoSuggestions: Boolean = false,
    val allowSuggestions: Boolean = true,
    val allowAnalysis: Boolean = true,
    val allowAutoCorrect: Boolean = true,
    val allowAutoCap: Boolean = true,
    /** Composing spans; a TYPE_NULL editor takes key events and committed text only. */
    val allowComposing: Boolean = true,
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

        fun fromEditorInfo(
            info: EditorInfo?,
            honorAppNoSuggestions: Boolean = false,
            isUserUnlocked: Boolean = true,
        ): FieldPolicy {
            if (info == null) {
                return DEFAULT.copy(
                    allowSuggestions = false,
                    allowAnalysis = false,
                    allowAutoCorrect = false,
                    allowAutoCap = false,
                    allowComposing = false,
                    disabledReason = "No input field",
                )
            }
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

            val appNoSuggestions = inputClass == InputType.TYPE_CLASS_TEXT &&
                (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

            // Honor app no-suggestions / URI-email restrictions only when the user explicitly opts in.
            // Password fields, Direct Boot lock, and numeric/phone/datetime fields always stay gated.
            val blockedByAppDirective = honorAppNoSuggestions && (appNoSuggestions || isUriOrEmail)

            val disabledReason = when {
                !isUserUnlocked -> "Device locked (Direct Boot)"
                isPassword -> "Password field (McPhee off)"
                isNumeric -> "Numeric field"
                blockedByAppDirective && appNoSuggestions -> "No-suggestions field"
                blockedByAppDirective && isUriOrEmail -> "URL / email field"
                else -> null
            }

            val allowTextAssist = isUserUnlocked && !isPassword && !isNumeric && !blockedByAppDirective

            return FieldPolicy(
                isPasswordField = isPassword,
                isIncognitoField = isIncognito,
                isNumericOrCodeField = isNumeric,
                isUriOrEmailField = isUriOrEmail,
                appRequestedNoSuggestions = appNoSuggestions,
                allowSuggestions = allowTextAssist,
                allowAnalysis = allowTextAssist,
                allowAutoCorrect = allowTextAssist,
                allowAutoCap = allowTextAssist,
                allowComposing = allowTextAssist && inputClass != InputType.TYPE_NULL,
                allowTelemetry = !isPassword && !isIncognito,
                allowClipboardCapture = !isPassword && !isIncognito,
                allowPrivateSnippets = !isPassword && !isIncognito,
                allowAi = !isPassword && !isIncognito,
                disabledReason = disabledReason,
            )
        }
    }
}

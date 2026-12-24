package com.fuseki.mcpheekeyboard.mcphee

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Why nothing about a field's content may be stored, learned from, or sent to an AI provider.
 * [code] is telemetry's `content_withheld`; [where] completes "... is disabled" on screen.
 */
enum class ContentWithheld(val code: String, val where: String) {
    PASSWORD("password", "in password fields"),
    /** Number, phone and date-time fields: one-time codes and card numbers are typed there. */
    NUMBER("number", "in number fields"),
    /** The app asked keyboards to learn nothing from the field. */
    NO_LEARNING("no_learning", "in private fields"),
    LOCKED("locked", "until the phone is unlocked"),
}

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
    /** The field asks for a capital at the start of every word, so one there says nothing about the word. */
    val capitalizesWords: Boolean = false,
    /** Composing spans; a TYPE_NULL editor takes key events and committed text only. */
    val allowComposing: Boolean = true,
    val allowPrivateSnippets: Boolean = true,
    /** Decides alone whether the field's content may be stored, learned from, or sent; null when it may. */
    val contentWithheld: ContentWithheld? = null,
    val disabledReason: String? = null,
) {
    val isSensitiveField: Boolean
        get() = isPasswordField || isIncognitoField

    companion object {
        val DEFAULT = FieldPolicy()

        /** Input classes of [ContentWithheld.NUMBER]. */
        val NUMBER_CLASSES = setOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)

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
                    contentWithheld = ContentWithheld.LOCKED.takeIf { !isUserUnlocked },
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

            val isNumeric = inputClass in NUMBER_CLASSES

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

            // The field's own reasons first: they still hold once the phone is unlocked.
            val contentWithheld = when {
                isPassword -> ContentWithheld.PASSWORD
                isNumeric -> ContentWithheld.NUMBER
                isIncognito -> ContentWithheld.NO_LEARNING
                !isUserUnlocked -> ContentWithheld.LOCKED
                else -> null
            }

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
                capitalizesWords = inputClass == InputType.TYPE_CLASS_TEXT &&
                    (flags and (InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)) != 0,
                allowComposing = allowTextAssist && inputClass != InputType.TYPE_NULL,
                allowPrivateSnippets = !isPassword && !isIncognito,
                contentWithheld = contentWithheld,
                disabledReason = disabledReason,
            )
        }
    }
}

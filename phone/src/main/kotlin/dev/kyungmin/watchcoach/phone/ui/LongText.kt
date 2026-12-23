package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import dev.kyungmin.watchcoach.phone.DisplayLabels

/** One line in Korean, as designed; the longer languages may wrap once instead of being cut off. */
@Composable
internal fun longTextLines(): Int = if (DisplayLabels.isKorean(LocalContext.current)) 1 else 2

/** Long words in a narrow column break with a hyphen, by the rules of the language on screen. Korean keeps the plain style. */
@Composable
internal fun hyphenatedStyle(): TextStyle {
    val context = LocalContext.current
    if (DisplayLabels.isKorean(context)) return LocalTextStyle.current
    return LocalTextStyle.current.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph,
        localeList = LocaleList(context.resources.configuration.locales[0].toLanguageTag()))
}

private val germanParts = Regex("(?<=\\p{L}{3})(?=(?i:bank|drücken|hantel|presse|heben|ziehen|rudern|beugen|strecken|maschine|stütz))")

/**
 * German gym names are long compounds. A soft hyphen (invisible unless the line breaks there) marks where each part
 * starts, so a narrow tile never cuts one in the middle of a syllable, even on a phone without hyphenation rules.
 */
internal fun softHyphenated(text: String, language: String): String =
    if (language != "de") text else germanParts.replace(text, "\u00AD")

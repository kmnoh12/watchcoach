package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import dev.kyungmin.watchcoach.phone.DisplayLabels

/** Korean names wrap between words, not inside one ("풀 / 업"). Needs Android 13; older phones wrap as before. */
internal val WholeWords = LineBreak(LineBreak.Strategy.HighQuality, LineBreak.Strictness.Normal, LineBreak.WordBreak.Phrase)

/** The largest system fonts (above 1.5): rows grow and reflow instead of cutting text off. Smaller settings keep their layout. */
@Composable
internal fun veryLargeText(): Boolean = LocalDensity.current.fontScale > 1.5f

/** One line in Korean, as designed; the longer languages may wrap once instead of being cut off. */
@Composable
internal fun longTextLines(): Int = if (veryLargeText()) 3 else if (DisplayLabels.isKorean(LocalContext.current)) 1 else 2

/** Text in a dialog or sheet: Korean wraps between words. The other languages hyphenate long words once the font is enlarged. */
@Composable
internal fun wordStyle(): TextStyle =
    if (DisplayLabels.isKorean(LocalContext.current)) LocalTextStyle.current.copy(lineBreak = WholeWords)
    else if (LocalDensity.current.fontScale > 1f) hyphenatedStyle() else LocalTextStyle.current

/** A title that may carry a German exercise name: its parts can move to the next line whole. */
@Composable
internal fun wordText(text: String): String = softHyphenated(text, LocalContext.current.resources.configuration.locales[0].language)

/**
 * A label in a fixed space. With an enlarged system font, one that would be cut off or broken inside a word steps down
 * until it fits, never below the size it has at the normal font. At the normal font it is a plain Text.
 * [minScale] below 1 is for tiles too narrow for a long word even at the normal font.
 */
@Composable
internal fun FitText(
    text: String, color: Color, fontSize: TextUnit, modifier: Modifier = Modifier, fontWeight: FontWeight? = null,
    maxLines: Int = 1, textAlign: TextAlign? = null, lineHeight: TextUnit = TextUnit.Unspecified,
    style: TextStyle = LocalTextStyle.current, minScale: Float = 1f,
) {
    val fontScale = LocalDensity.current.fontScale
    var shrink by remember(text, fontScale, maxLines) { mutableStateOf(1f) }
    Text(text, color = color, fontSize = fontSize * shrink, fontWeight = fontWeight, maxLines = maxLines, softWrap = maxLines > 1,
        textAlign = textAlign, style = style, lineHeight = if (lineHeight.isSpecified) lineHeight * shrink else lineHeight, modifier = modifier,
        onTextLayout = { layout ->
            val floor = minScale / fontScale
            if ((fontScale > 1f || minScale < 1f) && shrink > floor && (layout.hasVisualOverflow || layout.breaksInsideWord())) shrink = maxOf(floor, shrink - 0.05f)
        })
}

private fun TextLayoutResult.breaksInsideWord(): Boolean {
    val value = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end > 0 && end < value.length && value[end - 1].isLetter() && value[end].isLetter()
    }
}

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

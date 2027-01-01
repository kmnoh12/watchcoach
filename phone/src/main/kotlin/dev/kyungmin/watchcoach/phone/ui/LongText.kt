package dev.kyungmin.watchcoach.phone.ui

import android.os.Build
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import dev.kyungmin.watchcoach.phone.DisplayLabels

/** Korean names wrap between words, not inside one ("풀 / 업"). Korean phrase breaking arrived in Android 15 (API 35). */
internal val WholeWords = LineBreak(LineBreak.Strategy.HighQuality, LineBreak.Strictness.Normal, LineBreak.WordBreak.Phrase)

/** Android 15 (API 35) added Korean support to [LineBreak.WordBreak.Phrase]; older versions need word joiners. */
internal fun needsKoreanWordJoiners(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt < 35

/**
 * Inserts invisible word joiners (\u2060) inside each whitespace-separated token so Android 10–14 wrap between Korean
 * words instead of inside one. Keeps whitespace (spaces, newlines, tabs) and UTF-16 surrogate pairs intact.
 */
internal fun wholeWords(text: String): String {
    if (text.length <= 1) return text
    val out = StringBuilder(text.length * 2)
    var i = 0
    var inToken = false
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val count = Character.charCount(cp)
        if (Character.isWhitespace(cp)) {
            out.appendCodePoint(cp)
            inToken = false
        } else {
            if (inToken) out.append('\u2060')
            out.appendCodePoint(cp)
            inToken = true
        }
        i += count
    }
    return out.toString()
}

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
 * Text that wraps between Korean words on every supported Android version (API 29+):
 * - Android 15+ (API 35+): relies on native [WholeWords] ([LineBreak.WordBreak.Phrase]) with the original string.
 * - Android 10–14 (API 29–34): adds invisible word joiners for layout only while keeping TalkBack semantics equal to [text].
 * - Non-Korean locales: keeps [style] and [text] untouched (applying German soft-hyphenation only when [hyphenate] is true).
 */
@Composable
internal fun WordText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    maxLines: Int = Int.MAX_VALUE,
    style: TextStyle = LocalTextStyle.current,
    hyphenate: Boolean = false,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val context = LocalContext.current
    val korean = DisplayLabels.isKorean(context)
    val useJoiners = korean && needsKoreanWordJoiners()
    val language = context.resources.configuration.locales[0].language
    val display = remember(text, useJoiners, hyphenate, language) {
        when {
            useJoiners -> wholeWords(text)
            !korean && hyphenate -> softHyphenated(text, language)
            else -> text
        }
    }
    val effectiveStyle = if (korean && style.lineBreak != WholeWords) style.copy(lineBreak = WholeWords) else style
    val effectiveModifier = if (useJoiners) modifier.semantics { this.text = AnnotatedString(text) } else modifier
    Text(
        text = display,
        modifier = effectiveModifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        textAlign = textAlign,
        lineHeight = lineHeight,
        overflow = overflow,
        maxLines = maxLines,
        style = effectiveStyle,
        onTextLayout = onTextLayout,
    )
}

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
    val korean = DisplayLabels.isKorean(LocalContext.current)
    val useJoiners = korean && maxLines > 1 && needsKoreanWordJoiners()
    val display = remember(text, useJoiners) { if (useJoiners) wholeWords(text) else text }
    val effectiveStyle = if (korean && maxLines > 1 && style.lineBreak != WholeWords) style.copy(lineBreak = WholeWords) else style
    val effectiveModifier = if (useJoiners) modifier.semantics { this.text = AnnotatedString(text) } else modifier
    var shrink by remember(text, fontScale, maxLines) { mutableStateOf(1f) }
    Text(display, color = color, fontSize = fontSize * shrink, fontWeight = fontWeight, maxLines = maxLines, softWrap = maxLines > 1,
        textAlign = textAlign, style = effectiveStyle, lineHeight = if (lineHeight.isSpecified) lineHeight * shrink else lineHeight,
        modifier = effectiveModifier,
        onTextLayout = { layout ->
            val floor = minScale / fontScale
            if ((fontScale > 1f || minScale < 1f) && shrink > floor && (layout.hasVisualOverflow || layout.breaksInsideWord())) shrink = maxOf(floor, shrink - 0.05f)
        })
}

private fun TextLayoutResult.breaksInsideWord(): Boolean {
    val value = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        val prev = (end - 1 downTo 0).firstOrNull { value[it] != '\u2060' }?.let(value::get)
        val next = (end until value.length).firstOrNull { value[it] != '\u2060' }?.let(value::get)
        prev != null && next != null && prev.isLetter() && next.isLetter()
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

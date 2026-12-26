package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.CodeBgDark
import com.example.ui.theme.CodeComment
import com.example.ui.theme.CodeDefault
import com.example.ui.theme.CodeHeaderDark
import com.example.ui.theme.CodeKeyword
import com.example.ui.theme.CodeNumber
import com.example.ui.theme.CodeString
import com.example.ui.theme.CodeType
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalZerionTextScale
import com.example.ui.theme.ZerionBorder
import com.example.ui.theme.ZerionSuccess
import com.example.ui.theme.ZerionTextMuted
import kotlinx.coroutines.delay

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Code(val language: String, val content: String) : MdBlock
    data class Diagram(val title: String, val steps: List<Pair<String, String>>) : MdBlock
    data class Chart(val title: String, val bars: List<Triple<String, Float, String>>) : MdBlock
    data class Callout(val title: String, val body: String) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Numbered(val number: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data object Divider : MdBlock
    data class Paragraph(val text: String) : MdBlock
}

data class ParsedAssistantContent(
    val bodyMarkdown: String,
    val followUps: List<String>
)

fun extractFollowUps(rawMarkdown: String): ParsedAssistantContent {
    val followUpRegex = Regex("```followup\\s*\\n([\\s\\S]*?)(?:```|$)", RegexOption.IGNORE_CASE)
    val match = followUpRegex.find(rawMarkdown) ?: return ParsedAssistantContent(rawMarkdown, emptyList())
    val suggestions = match.groupValues[1]
        .lineSequence()
        .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
        .filter { it.length in 3..80 }
        .distinct()
        .take(3)
        .toList()
    val cleaned = rawMarkdown.replaceRange(match.range, "").trim()
    return ParsedAssistantContent(bodyMarkdown = cleaned, followUps = suggestions)
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    onCodeCopied: () -> Unit = {}
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val scale = LocalZerionTextScale.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = parseInlineMarkdown(block.text, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                        style = style,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                is MdBlock.Code -> {
                    CodeBlockCard(
                        language = block.language,
                        code = block.content,
                        onCopy = onCodeCopied
                    )
                }
                is MdBlock.Diagram -> {
                    VisualDiagramCard(title = block.title, steps = block.steps, onCopy = onCodeCopied)
                }
                is MdBlock.Chart -> {
                    VisualChartCard(title = block.title, bars = block.bars)
                }
                is MdBlock.Callout -> {
                    CalloutCard(title = block.title, body = block.body)
                }
                is MdBlock.Table -> {
                    MarkdownTable(headers = block.headers, rows = block.rows)
                }
                is MdBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp, end = 10.dp)
                        )
                        Text(
                            text = parseInlineMarkdown(block.text, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Numbered -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "${block.number}.",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 2.dp, end = 8.dp)
                        )
                        Text(
                            text = parseInlineMarkdown(block.text, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .padding(vertical = 8.dp, horizontal = 12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(20.dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = parseInlineMarkdown(block.text, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                MdBlock.Divider -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
                is MdBlock.Paragraph -> {
                    Text(
                        text = parseInlineMarkdown(block.text, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = (15.2f * scale).sp,
                            lineHeight = (23.5f * scale).sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    language: String,
    code: String,
    onCopy: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val highlighted = remember(code, language) { highlightCode(code) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)),
        color = CodeBgDark,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, ZerionBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CodeHeaderDark)
                    .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = language.ifBlank { "code" }.lowercase(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = ZerionTextMuted
                )
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                        onCopy()
                    },
                    modifier = Modifier.testTag("copy_code_button")
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = if (copied) "Code copied" else "Copy code",
                        tint = if (copied) ZerionSuccess else ZerionTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.8.sp,
                        lineHeight = 19.5.sp
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(14.dp)
                )
            }
        }
    }
}

@Composable
private fun MarkdownTable(headers: List<String>, rows: List<List<String>>) {
    val borderColor = MaterialTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .horizontalScroll(rememberScrollState())
    ) {
        Column {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                headers.forEach { header ->
                    Text(
                        text = header.trim(),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .width(140.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }
            rows.forEach { row ->
                HorizontalDivider(color = borderColor)
                Row {
                    headers.indices.forEach { i ->
                        Text(
                            text = row.getOrNull(i)?.trim().orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .width(140.dp)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun parseMarkdownBlocks(input: String): List<MdBlock> {
    val lines = input.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MdBlock>()
    var i = 0
    val paragraphBuffer = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraphBuffer.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paragraphBuffer.joinToString("\n")))
            paragraphBuffer.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.startsWith("```")) {
            flushParagraph()
            val lang = trimmed.removePrefix("```").trim().lowercase()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            when (lang) {
                "diagram" -> {
                    val parsed = parseDiagramBlock(codeLines)
                    if (parsed.steps.isNotEmpty()) blocks.add(parsed)
                }
                "chart" -> {
                    val parsed = parseChartBlock(codeLines)
                    if (parsed.bars.isNotEmpty()) blocks.add(parsed)
                }
                "callout" -> {
                    val parsed = parseCalloutBlock(codeLines)
                    if (parsed.body.isNotBlank()) blocks.add(parsed)
                }
                "followup" -> {
                    // Rendered separately as interactive chips beneath the reply
                }
                else -> blocks.add(MdBlock.Code(lang, codeLines.joinToString("\n")))
            }
            i++
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        if (trimmed.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$"))) {
            flushParagraph()
            blocks.add(MdBlock.Divider)
            i++
            continue
        }

        // Table detection
        if (trimmed.startsWith("|") && trimmed.endsWith("|") &&
            i + 1 < lines.size && lines[i + 1].trim().matches(Regex("^\\|[\\s:\\-|]+\\|$"))
        ) {
            flushParagraph()
            val headers = trimmed.trim('|').split("|")
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size) {
                val rTrim = lines[i].trim()
                if (rTrim.startsWith("|") && rTrim.endsWith("|")) {
                    rows.add(rTrim.trim('|').split("|"))
                    i++
                } else break
            }
            blocks.add(MdBlock.Table(headers, rows))
            continue
        }

        val headingMatch = Regex("^(#{1,4})\\s+(.*)$").find(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2]))
            i++
            continue
        }

        if (trimmed.startsWith("> ")) {
            flushParagraph()
            blocks.add(MdBlock.Quote(trimmed.removePrefix("> ").trim()))
            i++
            continue
        }

        val bulletMatch = Regex("^[-*•]\\s+(.*)$").find(trimmed)
        if (bulletMatch != null) {
            flushParagraph()
            blocks.add(MdBlock.Bullet(bulletMatch.groupValues[1]))
            i++
            continue
        }

        val numMatch = Regex("^(\\d+)[.)]\\s+(.*)$").find(trimmed)
        if (numMatch != null) {
            flushParagraph()
            blocks.add(MdBlock.Numbered(numMatch.groupValues[1], numMatch.groupValues[2]))
            i++
            continue
        }

        paragraphBuffer.add(line)
        i++
    }
    flushParagraph()
    return blocks
}

private fun parseInlineMarkdown(
    text: String,
    codeBg: androidx.compose.ui.graphics.Color,
    codeFg: androidx.compose.ui.graphics.Color
): AnnotatedString = buildAnnotatedString {
    val pattern = Regex("(`[^`]+`|\\*\\*[^*]+\\*\\*|\\*[^*\\n]+\\*)")
    var lastIndex = 0
    for (match in pattern.findAll(text)) {
        if (match.range.first > lastIndex) {
            append(text.substring(lastIndex, match.range.first))
        }
        val token = match.value
        when {
            token.startsWith("`") && token.endsWith("`") -> {
                withStyle(
                    SpanStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        background = codeBg.copy(alpha = 0.7f),
                        color = codeFg,
                        fontSize = 13.sp
                    )
                ) {
                    append(" ${token.drop(1).dropLast(1)} ")
                }
            }
            token.startsWith("**") && token.endsWith("**") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(token.drop(2).dropLast(2))
                }
            }
            token.startsWith("*") && token.endsWith("*") -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(token.drop(1).dropLast(1))
                }
            }
        }
        lastIndex = match.range.last + 1
    }
    if (lastIndex < text.length) {
        append(text.substring(lastIndex))
    }
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "data", "sealed", "return", "if", "else",
    "when", "for", "while", "try", "catch", "finally", "import", "package", "private", "public",
    "internal", "override", "suspend", "true", "false", "null", "def", "from", "as", "async",
    "await", "const", "let", "function", "export", "default", "new", "this", "SELECT", "FROM",
    "WHERE", "INSERT", "UPDATE", "DELETE", "JOIN", "CREATE", "TABLE", "in", "is", "not", "and", "or",
    "print", "println", "None", "lambda", "with", "yield", "elif", "pass", "break", "continue"
)

private fun highlightCode(code: String): AnnotatedString = buildAnnotatedString {
    val tokenRegex = Regex("(//[^\\n]*|#[^\\n]*|/\\*[\\s\\S]*?\\*/|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b\\d+(?:\\.\\d+)?\\b|\\b[A-Za-z_][A-Za-z0-9_]*\\b)")
    var last = 0
    for (m in tokenRegex.findAll(code)) {
        if (m.range.first > last) {
            withStyle(SpanStyle(color = CodeDefault)) {
                append(code.substring(last, m.range.first))
            }
        }
        val tok = m.value
        val color = when {
            tok.startsWith("//") || tok.startsWith("#") || tok.startsWith("/*") -> CodeComment
            tok.startsWith("\"") || tok.startsWith("'") -> CodeString
            tok.first().isDigit() -> CodeNumber
            tok in CODE_KEYWORDS -> CodeKeyword
            tok.first().isUpperCase() -> CodeType
            else -> CodeDefault
        }
        withStyle(SpanStyle(color = color)) {
            append(tok)
        }
        last = m.range.last + 1
    }
    if (last < code.length) {
        withStyle(SpanStyle(color = CodeDefault)) {
            append(code.substring(last))
        }
    }
}

private fun parseDiagramBlock(rawLines: List<String>): MdBlock.Diagram {
    var title = "Visual Overview"
    val steps = mutableListOf<Pair<String, String>>()
    rawLines.map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        if (line.startsWith("Title:", ignoreCase = true)) {
            title = line.substringAfter(":").trim().ifBlank { title }
        } else {
            val cleaned = line.removePrefix("-").removePrefix("*").removePrefix("•").trim()
            val parts = cleaned.split(Regex("\\s*(?:->|→|=>|:)\\s*"), limit = 2)
            if (parts.size == 2) {
                steps.add(parts[0].trim() to parts[1].trim())
            } else {
                steps.add(cleaned to "")
            }
        }
    }
    return MdBlock.Diagram(title = title, steps = steps)
}

private fun parseChartBlock(rawLines: List<String>): MdBlock.Chart {
    var title = "Visual Comparison"
    val bars = mutableListOf<Triple<String, Float, String>>()
    val numRegex = Regex("-?\\d+(?:[.,]\\d+)?")
    rawLines.map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        if (line.startsWith("Title:", ignoreCase = true)) {
            title = line.substringAfter(":").trim().ifBlank { title }
        } else {
            val parts = line.split("|", limit = 2)
            if (parts.size == 2) {
                val label = parts[0].trim().removePrefix("-").removePrefix("•").trim()
                val rawVal = parts[1].trim()
                val numeric = numRegex.find(rawVal.replace(",", ""))?.value?.toFloatOrNull() ?: 0f
                if (label.isNotEmpty() && numeric > 0f) {
                    bars.add(Triple(label, numeric, rawVal))
                }
            }
        }
    }
    return MdBlock.Chart(title = title, bars = bars)
}

private fun parseCalloutBlock(rawLines: List<String>): MdBlock.Callout {
    var title = "Key Takeaway"
    val bodyLines = mutableListOf<String>()
    rawLines.map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        if (line.startsWith("Title:", ignoreCase = true) && bodyLines.isEmpty()) {
            title = line.substringAfter(":").trim().ifBlank { title }
        } else {
            bodyLines.add(line)
        }
    }
    return MdBlock.Callout(title = title, body = bodyLines.joinToString("\n"))
}

@Composable
private fun VisualDiagramCard(
    title: String,
    steps: List<Pair<String, String>>,
    onCopy: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountTree,
                            contentDescription = "Diagram",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = {
                        val plain = buildString {
                            appendLine(title)
                            steps.forEachIndexed { idx, (label, desc) ->
                                appendLine(if (desc.isBlank()) "${idx + 1}. $label" else "${idx + 1}. $label -> $desc")
                            }
                        }.trim()
                        clipboard.setText(AnnotatedString(plain))
                        onCopy()
                    },
                    modifier = Modifier.testTag("copy_diagram_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy diagram",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            steps.forEachIndexed { index, (label, desc) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(28.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        if (index < steps.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(if (desc.isNotBlank()) 30.dp else 18.dp)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = if (index < steps.lastIndex) 8.dp else 0.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (desc.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualChartCard(
    title: String,
    bars: List<Triple<String, Float, String>>
) {
    val maxVal = remember(bars) { bars.maxOfOrNull { it.second }?.coerceAtLeast(1f) ?: 1f }
    val palette = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.75f)
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BarChart,
                        contentDescription = "Chart",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            bars.forEachIndexed { idx, (label, value, rawValue) ->
                val fraction = (value / maxVal).coerceIn(0.06f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = rawValue,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(10.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette[idx % palette.size])
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalloutCard(title: String, body: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lightbulb,
                contentDescription = "Key takeaway",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = parseInlineMarkdown(
                        body,
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.onSurface
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

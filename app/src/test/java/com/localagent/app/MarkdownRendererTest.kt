package com.localagent.app

import androidx.compose.ui.graphics.Color
import com.localagent.app.ui.components.MdBlock
import com.localagent.app.ui.components.parseInlineSpans
import com.localagent.app.ui.components.parseMarkdownBlocks
import com.localagent.app.ui.components.stripMarkdownForSpeech
import org.junit.Assert.*
import org.junit.Test

class MarkdownRendererTest {

    @Test
    fun parseMarkdownBlocks_parsesHeadingsTaskListsTablesCodeAndQuotes() {
        val md = """
            # Main Title
            ## Subheading

            Here is a paragraph with ~~old~~ **bold** text.

            - [x] Finished item
            - [ ] Pending item
            - Regular bullet
            1. Numbered step

            > Quoted insight

            | Model | Speed |
            | --- | --- |
            | Qwen 3B | 25 tok/s |

            ```kotlin
            val x = 42
            ```

            ---
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 1 && it.text == "Main Title" })
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 2 && it.text == "Subheading" })
        assertTrue(blocks.any { it is MdBlock.BulletItem && it.checked == true && it.text == "Finished item" })
        assertTrue(blocks.any { it is MdBlock.BulletItem && it.checked == false && it.text == "Pending item" })
        assertTrue(blocks.any { it is MdBlock.BulletItem && it.checked == null && it.text == "Regular bullet" })
        assertTrue(blocks.any { it is MdBlock.BulletItem && it.bullet == "1." && it.text == "Numbered step" })
        assertTrue(blocks.any { it is MdBlock.BlockQuote && it.text == "Quoted insight" })
        val table = blocks.filterIsInstance<MdBlock.Table>().firstOrNull()
        assertNotNull(table)
        assertEquals(listOf("Model", "Speed"), table!!.headers)
        assertEquals(listOf(listOf("Qwen 3B", "25 tok/s")), table.rows)
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().firstOrNull()
        assertNotNull(code)
        assertEquals("kotlin", code!!.lang)
        assertEquals("val x = 42", code.code)
        assertTrue(blocks.any { it is MdBlock.Rule })
    }

    @Test
    fun parseInlineSpans_handlesBoldItalicCodeStrikethroughAndLinks() {
        val annotated = parseInlineSpans(
            text = "Use `code`, **bold**, *italic*, ~~strike~~, and [Docs](https://example.com/docs)",
            accentColor = Color.Blue,
            codeBg = Color.LightGray,
            onOpenUrl = null
        )
        assertTrue(annotated.text.contains("code"))
        assertTrue(annotated.text.contains("bold"))
        assertTrue(annotated.text.contains("italic"))
        assertTrue(annotated.text.contains("strike"))
        assertTrue(annotated.text.contains("Docs"))
        assertFalse(annotated.text.contains("~~"))
        assertFalse(annotated.text.contains("**"))
        assertTrue(annotated.spanStyles.size >= 5)
    }

    @Test
    fun stripMarkdownForSpeech_cleansCodeFencesAndLinks() {
        val cleaned = stripMarkdownForSpeech("## Header\nCheck [Guide](https://example.com) and `cmd`.\n```kt\nfun a(){}\n```")
        assertTrue(cleaned.contains("Header"))
        assertTrue(cleaned.contains("Guide"))
        assertTrue(cleaned.contains("Code snippet omitted"))
        assertFalse(cleaned.contains("https://example.com"))
        assertFalse(cleaned.contains("```"))
    }
}

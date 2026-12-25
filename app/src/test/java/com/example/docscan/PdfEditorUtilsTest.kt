package com.example.docscan

import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.PdfHighlightColor
import com.example.docscan.model.PdfHighlightSerializer
import com.example.docscan.model.PdfHighlightStroke
import com.example.docscan.model.PdfPageEdit
import com.example.docscan.model.PdfPageRangeParser
import com.example.docscan.model.PdfStrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfEditorUtilsTest {

    @Test
    fun parseRange_validMixedExpression_returnsOrderedZeroBasedIndices() {
        val result = PdfPageRangeParser.parse("1-3, 5, 2", totalPages = 6)
        assertTrue(result.isSuccess)
        assertEquals(listOf(0, 1, 2, 4), result.getOrThrow())
    }

    @Test
    fun parseRange_reversedRange_preservesRequestedOrder() {
        val result = PdfPageRangeParser.parse("4-2", totalPages = 5)
        assertTrue(result.isSuccess)
        assertEquals(listOf(3, 2, 1), result.getOrThrow())
    }

    @Test
    fun parseRange_outOfBounds_failsCleanly() {
        val result = PdfPageRangeParser.parse("1-9", totalPages = 5)
        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull()?.message)
    }

    @Test
    fun parseRange_emptyOrInvalid_failsCleanly() {
        assertTrue(PdfPageRangeParser.parse("", totalPages = 5).isFailure)
        assertTrue(PdfPageRangeParser.parse("abc", totalPages = 5).isFailure)
        assertTrue(PdfPageRangeParser.parse("1-2-3", totalPages = 5).isFailure)
        assertTrue(PdfPageRangeParser.parse("1", totalPages = 0).isFailure)
    }

    @Test
    fun movePage_reordersWithoutLosingItems() {
        val pages = listOf(
            PdfPageEdit(id = "a", sourcePdfPath = "/tmp/doc.pdf", sourcePageIndex = 0),
            PdfPageEdit(id = "b", sourcePdfPath = "/tmp/doc.pdf", sourcePageIndex = 1),
            PdfPageEdit(id = "c", sourcePdfPath = "/tmp/doc.pdf", sourcePageIndex = 2)
        )
        val moved = PdfPageRangeParser.movePage(pages, fromIndex = 0, toIndex = 2)
        assertEquals(listOf("b", "c", "a"), moved.map { it.id })

        val unchanged = PdfPageRangeParser.movePage(pages, fromIndex = 0, toIndex = 99)
        assertEquals(listOf("a", "b", "c"), unchanged.map { it.id })
    }

    @Test
    fun rotatePage_updatesRotationAndRotatesCropQuad() {
        val quad = DocumentQuad(
            topLeft = NormPoint(0.1f, 0.2f),
            topRight = NormPoint(0.8f, 0.2f),
            bottomRight = NormPoint(0.8f, 0.9f),
            bottomLeft = NormPoint(0.1f, 0.9f)
        )
        val pages = listOf(
            PdfPageEdit(id = "p1", sourcePdfPath = "/tmp/doc.pdf", sourcePageIndex = 0, cropQuad = quad)
        )
        val rotated = PdfPageRangeParser.rotatePage(pages, "p1", 90)
        assertEquals(90, rotated[0].rotationDegrees)
        assertNotNull(rotated[0].cropQuad)
        assertEquals(0.1f, rotated[0].cropQuad!!.topLeft.x, 0.001f)
        assertEquals(0.1f, rotated[0].cropQuad!!.topLeft.y, 0.001f)
        assertEquals(0.8f, rotated[0].cropQuad!!.topRight.x, 0.001f)
        assertEquals(0.1f, rotated[0].cropQuad!!.topRight.y, 0.001f)

        val fullCircle = PdfPageRangeParser.rotatePage(
            PdfPageRangeParser.rotatePage(
                PdfPageRangeParser.rotatePage(rotated, "p1", 90),
                "p1", 90
            ),
            "p1", 90
        )
        assertEquals(0, fullCircle[0].rotationDegrees)
    }

    @Test
    fun highlightSerializer_roundTripPreservesColorWidthAndNormalizedPoints() {
        val strokes = listOf(
            PdfHighlightStroke(
                id = "s1",
                pageIndex = 2,
                colorArgb = PdfHighlightColor.GREEN.argb,
                widthNorm = 0.028f,
                points = listOf(PdfStrokePoint(0.1f, 0.2f), PdfStrokePoint(0.55f, 0.22f))
            ),
            PdfHighlightStroke(
                id = "s2",
                pageIndex = 0,
                colorArgb = PdfHighlightColor.PINK.argb,
                widthNorm = 0.042f,
                points = listOf(PdfStrokePoint(0.3f, 0.4f))
            )
        )
        val encoded = PdfHighlightSerializer.encode(strokes)
        val decoded = PdfHighlightSerializer.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals("s1", decoded[0].id)
        assertEquals(2, decoded[0].pageIndex)
        assertEquals(PdfHighlightColor.GREEN.argb, decoded[0].colorArgb)
        assertEquals(0.028f, decoded[0].widthNorm, 0.0005f)
        assertEquals(2, decoded[0].points.size)
        assertEquals(0.55f, decoded[0].points[1].x, 0.0005f)
        assertEquals(PdfHighlightColor.PINK.argb, decoded[1].colorArgb)
    }
}

package io.github.betterzslf.ui.schedule

import kotlin.math.abs
import kotlin.test.*

/**
 * Pure geometry of the week board.
 *
 * These are layout assertions, not style preferences: the two defects the timetable reported were
 * both arithmetic. The date row and the grid disagreed about where a column starts, and the number
 * of text lines in a block was taken from a row count instead of from the space the card actually
 * has. Both are pinned here with the numbers they have to satisfy on a real phone, so a future
 * change to a gutter or a padding fails a test instead of silently clipping a location line.
 */
class ScheduleBoardGeometryTest {

    /** A 384dp phone: the smallest common Android width the seven-column grid must handle. */
    private val phonePageWidth = 384f
    /** Page padding 20dp each side plus the board card's 10dp inside margin, per ScheduleUiModel. */
    private val phoneBoardWidth = scheduleBoardWidthDp(phonePageWidth)
    private val columns = 7

    /** Total width of the seven day columns plus the axis gutter, i.e. what the board really uses. */
    private fun boardUsedWidth(geometry: ScheduleBoardGeometry, boardWidth: Float, columns: Int): Float =
        geometry.axisWidthDp + geometry.axisGapDp + geometry.columnWidthDp(boardWidth, columns) * columns

    @Test fun pageChromeIsChargedBeforeDecidingTheBoardFits() {
        // 60dp of the page is padding, not grid: 20dp page padding each side + 10dp card margin each side.
        assertEquals(324f, phoneBoardWidth)
        assertEquals(0f, scheduleBoardWidthDp(39f))
    }

    @Test fun dateRowAndGridShareOneColumnPartition() {
        for (boardWidth in listOf(240f, 304f, 324f, 500f, 720f)) {
            for (candidate in listOf(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.Compact)) {
                val used = boardUsedWidth(candidate, boardWidth, columns)
                // The partition never overflows the board, so no column is pushed outside the card.
                assertTrue(used <= boardWidth + 0.001f, "$candidate overflows $boardWidth by ${used - boardWidth}")

                // Every column starts exactly one column width after its neighbour, and column 0
                // starts after the axis gutter. This is the property the old header violated: it
                // added a gap after *every* weight cell instead of once, so column k started
                // k*4dp too far right.
                for (index in 0 until columns) {
                    val expected = candidate.axisWidthDp + candidate.axisGapDp + candidate.columnWidthDp(boardWidth, columns) * index
                    assertTrue(abs(candidate.columnStartDp(boardWidth, columns, index) - expected) < 0.001f)
                }
                val lastColumnEnd = candidate.columnStartDp(boardWidth, columns, columns - 1) +
                    candidate.columnWidthDp(boardWidth, columns)
                assertTrue(lastColumnEnd <= boardWidth + 0.001f)
            }
        }
    }

    @Test fun fiveDayWeekGivesEachColumnMoreRoomThanSevenDayWeek() {
        val week5 = ScheduleBoardGeometry.Standard.columnWidthDp(phoneBoardWidth, 5)
        val week7 = ScheduleBoardGeometry.Standard.columnWidthDp(phoneBoardWidth, 7)
        assertTrue(week5 > week7)
        // Hiding days is a narrowing: the remaining columns still fill the same board width and
        // still consume exactly the same axis gutter, so nothing shifts left.
        for (candidate in listOf(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.Compact)) {
            for (days in 3..7) {
                assertTrue(abs(boardUsedWidth(candidate, phoneBoardWidth, days) - phoneBoardWidth) < 0.001f)
            }
        }
        // The compact gutter still holds two 9sp digits (≈0.6em advance each, so ≈11dp) with room
        // to centre them, and the shorter date row still holds a 12sp weekday over a 14sp number.
        assertTrue(ScheduleBoardGeometry.Compact.axisWidthDp >= 12f)
        assertTrue(ScheduleBoardGeometry.Compact.headerHeightDp >= 12f + 14f)
    }

    @Test fun aPhoneSevenDayBoardNeedsTheCompactChrome() {
        // Standard chrome leaves a 384dp phone ~30dp of text per column, below the readable floor.
        assertTrue(ScheduleBoardGeometry.Standard.columnTextWidthDp(phoneBoardWidth, columns) <
            ScheduleBoardGeometry.MIN_COLUMN_TEXT_DP)
        val chosen = ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns)
        assertEquals(ScheduleBoardGeometry.Compact, chosen)
        assertTrue(chosen.columnTextWidthDp(phoneBoardWidth, columns) >= ScheduleBoardGeometry.MIN_COLUMN_TEXT_DP)
    }

    @Test fun wideLayoutKeepsTheDesignGeometry() {
        // A tablet/rail board has room to spare: no token is shrunk.
        val wideBoard = scheduleBoardWidthDp(840f)
        assertEquals(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.forBoard(wideBoard, columns))
        // A five-day week on a phone also keeps the design chrome.
        assertEquals(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.forBoard(phoneBoardWidth, 5))
        // Defensive: an unmeasured/zero width must not produce a negative or NaN partition.
        assertEquals(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.forBoard(Float.NaN, columns))
        assertEquals(ScheduleBoardGeometry.Standard, ScheduleBoardGeometry.forBoard(phoneBoardWidth, 0))
        assertEquals(0f, ScheduleBoardGeometry.Standard.columnWidthDp(phoneBoardWidth, 0))
    }

    @Test fun aOnePeriodBlockNeverDrawsMoreTextThanItsCardHolds() {
        val geometry = ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns)
        for (span in 1..4) {
            for (scale in listOf(1f, 1.15f, 1.3f)) {
                for (running in listOf(false, true)) {
                    val plan = geometry.textPlan(span, running, scale)
                    val gap = geometry.lineGapDp
                    val titleLines = plan.titleLines * geometry.titleLineHeightSp * scale
                    val metaLines = plan.metaLines * geometry.metaLineHeightSp * scale
                    val runningLines = if (plan.runningLabel) geometry.metaLineHeightSp * scale else 0f
                    val lineCount = plan.titleLines + plan.metaLines + if (plan.runningLabel) 1 else 0
                    val needed = titleLines + metaLines + runningLines + gap * (lineCount - 1)
                    val budget = geometry.blockUsableHeightDp(span)
                    assertTrue(needed <= budget + 0.01f,
                        "span=$span scale=$scale running=$running plan=$plan needs ${needed}dp of ${budget}dp")
                    // A card always names its course, however short the period is.
                    assertTrue(plan.titleLines >= 1)
                }
            }
        }
    }

    @Test fun tallBlocksKeepMoreTextThanShortOnes() {
        val geometry = ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns)
        val one = geometry.textPlan(1, running = false, fontScale = 1f)
        val three = geometry.textPlan(3, running = false, fontScale = 1f)
        assertEquals(1, one.titleLines)
        // The old rule allowed 3 title lines for a 3-row block but never checked the height; a
        // 3-row block has 97dp of content box, so it really can honour that.
        assertEquals(3, three.titleLines)
        assertTrue(three.metaLines >= 1)
        // A taller block is never worse than a shorter one.
        for (span in 1..4) {
            assertTrue(geometry.textPlan(span + 1, false).titleLines >= geometry.textPlan(span, false).titleLines)
        }
    }

    @Test fun theRunningLabelIsReservedBeforeTheLocationLine() {
        val geometry = ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns)
        val withLabel = geometry.textPlan(1, running = true, fontScale = 1f)
        // A one-row cell cannot hold three separate lines: the state label and the room line
        // compete for one slot, and the state label wins because colour alone is not a cue.
        assertTrue(withLabel.runningLabel)
        assertTrue(withLabel.metaLines == 0)
        val noLabel = geometry.textPlan(1, running = false, fontScale = 1f)
        assertFalse(noLabel.runningLabel)
        assertEquals(1, noLabel.metaLines)
    }

    @Test fun enlargedFontReducesLinesRatherThanOverflowing() {
        val geometry = ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns)
        val normal = geometry.textPlan(2, running = false, fontScale = 1f)
        val large = geometry.textPlan(2, running = false, fontScale = 1.6f)
        assertTrue(large.titleLines + large.metaLines <= normal.titleLines + normal.metaLines)
        assertTrue(large.titleLines >= 1)
        // A non-finite or non-positive scale must not produce a NaN plan.
        assertEquals(geometry.textPlan(2, false, 1f), geometry.textPlan(2, false, Float.NaN))
        assertEquals(geometry.textPlan(2, false, 1f), geometry.textPlan(2, false, 0f))
    }

    @Test fun sevenDayGridIsStillPreferredOnAPhone() {
        // 384dp is the screenshot device; the board must be a board there, not the day list.
        assertFalse(preferScheduleDayList(phonePageWidth, 1f))
        // The space saved by the compact chrome is what keeps it a grid: with the design chrome
        // the column text box is under the readability floor at this width.
        assertTrue(ScheduleBoardGeometry.Standard.columnTextWidthDp(phoneBoardWidth, columns) <
            ScheduleBoardGeometry.MIN_COLUMN_TEXT_DP)
        assertEquals(ScheduleBoardGeometry.Compact, ScheduleBoardGeometry.forBoard(phoneBoardWidth, columns))
        assertTrue(scheduleBoardColumnsReadable(phoneBoardWidth, columns, 1f))
    }

    @Test fun narrowPhoneAndLargeFontStillFallBackToTheDayList() {
        assertTrue(preferScheduleDayList(320f, 1f))
        assertTrue(preferScheduleDayList(360f, 1.25f))
        assertTrue(preferScheduleDayList(390f, 1.3f))
        assertFalse(preferScheduleDayList(390f, 1f))
    }

    @Test fun aScaledFontCanForceTheDayListBeforeTheDesignCeiling() {
        // 360dp at a 1.2 font scale is inside both design limits, but the compact column text box
        // (260dp board / 7 columns minus insets) can no longer hold one scaled room number, so the
        // list is the honest answer. At 1.0 the same page keeps the grid.
        assertTrue(preferScheduleDayList(360f, 1.2f))
        assertFalse(preferScheduleDayList(360f, 1f))
    }
}

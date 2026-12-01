package io.github.betterzslf.ui.schedule

/**
 * Tolerance for the "does this line fit" comparison, in dp. Float arithmetic on fractional gutters
 * produces values like `34.999998`, and a plan must not lose its last line to representation noise.
 */
private const val EPSILON = 0.01f

/**
 * How many lines each text of a course block may draw.
 *
 * The board used to hard-code this from the block's height in *rows* (two title lines for a
 * one-period cell, three for two or more) and then always appended a location line. On a 384dp
 * phone a one-period cell is 35dp tall, which leaves 25dp of content box after the block inset and
 * the card padding -- and three lines of 12sp/11sp need 37dp, so the location line and the second
 * title line were drawn outside the card and clipped. That is the "cramped cells" report: the text
 * was not merely tight, part of it was invisible.
 *
 * [titleLines] and [metaLines] are therefore derived from measured heights by [ScheduleBoardGeometry.textPlan],
 * never guessed, and a plan can never exceed the card it is drawn in.
 */
internal data class ScheduleBlockTextPlan(
    val titleLines: Int,
    val metaLines: Int,
    val runningLabel: Boolean,
)

/**
 * Pure geometry of the week board, in dp.
 *
 * Two defects this structure exists to make impossible:
 *
 * 1. **The date row and the grid did not share a column partition.** The header was one `Row` of
 *    `Spacer(24dp)` + seven `weight(1f)` cells under `Arrangement.spacedBy(4.dp)` — eight children,
 *    so seven 4dp gaps — while the body was `Column(24dp) + Spacer(4dp) + weight(1f)` split into
 *    seven, i.e. a single gap. On a 324dp board the date cells are `(324 - 24 - 28) / 7 = 38.86dp`
 *    and advance 42.86dp, while the grid columns are `(324 - 28) / 7 = 42.29dp` and advance
 *    42.29dp. Both rows still add up to the board width, which is why nothing *looked* broken in
 *    the code — but the date for Monday is centred 5.7dp left of the column it labels and Sunday
 *    2.3dp left, and every date cell is 3.4dp narrower than the column under it. Both rows now
 *    place their cells at [columnStartDp] with [columnWidthDp], so they cannot disagree.
 * 2. **Chrome was never charged against the column's text budget.** Axis, gap, block inset and
 *    card padding are ~38dp of non-text width per column before the page's own padding and the
 *    board card's inside margin. [forBoard] only compacts the chrome when the design chrome leaves
 *    a column below [MIN_COLUMN_TEXT_DP], so a wide layout is untouched.
 *
 * Line heights are kept as plain `sp` floats rather than `TextUnit` so the module stays testable
 * without a Compose host: the composable multiplies them by `fontScale`, and a plain unit test can
 * pin the partition, the readability floor and the "a plan fits its card" rule.
 */
internal data class ScheduleBoardGeometry(
    /** Reading column for period numbers (Ardot 14:177). */
    val axisWidthDp: Float = 24f,
    /** Gap between the axis gutter and the first day column (Ardot 14:48). */
    val axisGapDp: Float = 4f,
    /** Gap between the date row and the period grid. */
    val headerGapDp: Float = 6f,
    /** One period row (Ardot 14:178 lineHeight 35). */
    val rowHeightDp: Float = 35f,
    /** Date row height (Ardot 14:49 is 46x40 with a 1dp inner gap). */
    val headerHeightDp: Float = 40f,
    /** Inset between a block's cell edge and its card. */
    val blockInsetDp: Float = 1f,
    val cardPaddingHorizontalDp: Float = 4f,
    val cardPaddingVerticalDp: Float = 4f,
    /** Course title line height in sp (10sp type, Ardot 14:191). */
    val titleLineHeightSp: Float = 12f,
    /** Location line height in sp (9sp type). */
    val metaLineHeightSp: Float = 11f,
    /** Vertical gap between stacked lines inside a block. */
    val lineGapDp: Float = 2f,
) {
    /** Width left for the day columns once the period axis and its gap are charged. */
    public fun columnsAreaWidthDp(boardWidthDp: Float): Float =
        (boardWidthDp - axisWidthDp - axisGapDp).coerceAtLeast(0f)

    /** Width of one day column. Every day column is exactly this wide. */
    public fun columnWidthDp(boardWidthDp: Float, columns: Int): Float =
        if (columns <= 0) 0f else columnsAreaWidthDp(boardWidthDp) / columns

    /**
     * Left edge of column [index], measured from the board's own start edge. The date cell for a
     * weekday and that weekday's course blocks both start here; nothing else may compute a column
     * offset independently, which is what keeps the two rows aligned by construction.
     */
    public fun columnStartDp(boardWidthDp: Float, columns: Int, index: Int): Float =
        axisWidthDp + axisGapDp + columnWidthDp(boardWidthDp, columns) * index

    /** Width of a block's text box inside one column. */
    public fun columnTextWidthDp(boardWidthDp: Float, columns: Int): Float =
        (columnWidthDp(boardWidthDp, columns) - 2 * blockInsetDp - 2 * cardPaddingHorizontalDp)
            .coerceAtLeast(0f)

    /** Vertical content box of a block spanning [spanRows] period rows. */
    public fun blockUsableHeightDp(spanRows: Int): Float =
        (spanRows.coerceAtLeast(1) * rowHeightDp - 2 * blockInsetDp - 2 * cardPaddingVerticalDp)
            .coerceAtLeast(0f)

    /**
     * Lines that fit a block of [spanRows] rows without overflowing its card.
     *
     * Every line costs `gap + lineHeight` (a new child text and a wrapped line inside one text cost
     * the same), so the plan is a greedy simulation over a fixed priority order:
     *
     * 1. the title gets one line unconditionally -- a nameless card reads as a rendering failure;
     * 2. the 进行中 label on a running block, because §9.1 requires that state to survive as text
     *    and not only as the red outline;
     * 3. the location line, which is what the board is consulted for at a glance ("where am I going
     *    next"). A column is only ~38dp wide, so a *second* title line buys about three glyphs,
     *    while the first location line buys the room number;
     * 4. further title lines, up to the design cap of two (one-period) or three (multi-period);
     * 5. a second location line, which only a tall block can afford.
     *
     * The result is bounded by construction: `Σ lineHeight + gaps` stays within
     * [blockUsableHeightDp], which is what the tests assert. Only the `sp` line heights scale with
     * [fontScale] -- `dp` paddings and gaps do not, in this file or in Compose.
     */
    public fun textPlan(spanRows: Int, running: Boolean, fontScale: Float = 1f): ScheduleBlockTextPlan {
        val scale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
        val gap = lineGapDp
        val titleLine = titleLineHeightSp * scale
        val metaLine = metaLineHeightSp * scale
        val budget = blockUsableHeightDp(spanRows)
        var usedLines = 0
        var usedHeight = 0f
        fun fits(lineHeight: Float): Boolean {
            val cost = (if (usedLines == 0) 0f else gap) + lineHeight
            if (usedHeight + cost > budget + EPSILON) return false
            usedHeight += cost
            usedLines += 1
            return true
        }

        // 1. Mandatory first title line.
        fits(titleLine)
        var titleLines = 1
        // 2. The running label, before anything may grow: it is the only non-colour state cue.
        var runningLabel = false
        if (running && fits(metaLine)) runningLabel = true
        // 3. The location line, before the title is allowed a second line.
        var metaLines = 0
        if (fits(metaLine)) metaLines = 1
        // 4. More title lines, up to the design cap.
        val maxTitleLines = if (spanRows >= 2) 3 else 2
        while (titleLines < maxTitleLines && fits(titleLine)) titleLines += 1
        // 5. A second location line, only when a tall block still has room.
        if (metaLines == 1 && fits(metaLine)) metaLines = 2
        return ScheduleBlockTextPlan(titleLines = titleLines, metaLines = metaLines, runningLabel = runningLabel)
    }

    public companion object {
        /** Ardot P39 chrome: 24dp axis, 40dp date row, 35dp period rows. */
        public val Standard: ScheduleBoardGeometry = ScheduleBoardGeometry()

        /**
         * Phone chrome for a full seven-day week: the same tokens with less space between them.
         * The axis still holds two 9sp digits, the date row still holds a weekday and a day
         * number, and a block keeps half a dp of separation from its neighbour. Only the slack is
         * removed; no type size changes, so the design's rhythm survives.
         */
        public val Compact: ScheduleBoardGeometry = ScheduleBoardGeometry(
            axisWidthDp = 16f,
            axisGapDp = 3f,
            headerGapDp = 4f,
            headerHeightDp = 36f,
            blockInsetDp = 0.5f,
            cardPaddingHorizontalDp = 2.5f,
            cardPaddingVerticalDp = 2f,
        )

        /**
         * Text width a column needs before drawing the grid is worth it: one full room number
         * (`H4-612` at 9sp) or three 10sp Han glyphs per line, at the user's own font scale.
         */
        public const val MIN_COLUMN_TEXT_DP: Float = 33f

        /**
         * The chrome to draw [columns] day columns of [boardWidthDp].
         *
         * The design chrome is kept unless it fails [MIN_COLUMN_TEXT_DP]; the compact chrome is
         * then used only if it actually buys text width. A wide layout -- a tablet, a rail layout,
         * or a week with hidden days -- therefore renders exactly as drawn in Ardot.
         */
        public fun forBoard(boardWidthDp: Float, columns: Int): ScheduleBoardGeometry =
            if (shouldCompact(boardWidthDp, columns)) Compact else Standard

        /**
         * Whether the compact chrome is required at this board width.
         *
         * Exposed because it is the answer to "is this a wide layout?" — the composable needs it
         * for the date row (a shorter row) and the readability decision, and the test pins it.
         */
        public fun shouldCompact(boardWidthDp: Float, columns: Int): Boolean {
            if (columns <= 0 || !boardWidthDp.isFinite() || boardWidthDp <= 0f) return false
            if (Standard.columnTextWidthDp(boardWidthDp, columns) >= MIN_COLUMN_TEXT_DP) return false
            return Compact.columnTextWidthDp(boardWidthDp, columns) > Standard.columnTextWidthDp(boardWidthDp, columns)
        }
    }
}

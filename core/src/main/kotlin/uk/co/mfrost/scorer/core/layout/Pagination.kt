package uk.co.mfrost.scorer.core.layout

/** Splits a laid-out score into fixed-height pages, for printing and PDF export. */
object Pagination {

    /**
     * Fills pages with whole systems, top to bottom. The first page also
     * holds the [headerHeight] title block. A system taller than a page gets
     * a page to itself rather than being split.
     *
     * @return for each page, the indices of the systems on it.
     */
    fun paginate(headerHeight: Float, systemHeights: List<Float>, pageHeight: Float): List<List<Int>> {
        val pages = mutableListOf<MutableList<Int>>()
        var current = mutableListOf<Int>()
        var used = headerHeight
        systemHeights.forEachIndexed { i, h ->
            if (current.isNotEmpty() && used + h > pageHeight) {
                pages += current
                current = mutableListOf()
                used = 0f
            }
            current += i
            used += h
        }
        if (current.isNotEmpty() || pages.isEmpty()) pages += current
        return pages
    }
}

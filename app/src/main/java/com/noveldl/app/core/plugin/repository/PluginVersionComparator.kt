package com.noveldl.app.core.plugin.repository

/**
 * Semantic version comparator for LNReader plugin version strings (e.g. `1.0.4`, `2.10.0-beta.1`).
 */
object PluginVersionComparator {

    fun isNewer(candidate: String, installed: String): Boolean =
        compare(candidate, installed) > 0

    fun compare(left: String, right: String): Int {
        val (leftCore, leftPre) = splitCoreAndPrerelease(left)
        val (rightCore, rightPre) = splitCoreAndPrerelease(right)

        val maxParts = maxOf(leftCore.size, rightCore.size)
        for (i in 0 until maxParts) {
            val l = leftCore.getOrElse(i) { 0 }
            val r = rightCore.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }

        return when {
            leftPre == null && rightPre == null -> 0
            leftPre == null -> 1 // release > prerelease
            rightPre == null -> -1 // prerelease < release
            else -> comparePrerelease(leftPre, rightPre)
        }
    }

    private fun splitCoreAndPrerelease(raw: String): Pair<List<Int>, String?> {
        val normalized = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('+')
        val dashIdx = normalized.indexOf('-')
        val corePart = if (dashIdx >= 0) normalized.substring(0, dashIdx) else normalized
        val prePart = if (dashIdx >= 0) normalized.substring(dashIdx + 1).ifBlank { null } else null

        val numericCore = corePart.split('.')
            .map { segment ->
                segment.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
        return numericCore to prePart
    }

    private fun comparePrerelease(left: String, right: String): Int {
        val leftParts = left.split('.')
        val rightParts = right.split('.')
        val maxParts = maxOf(leftParts.size, rightParts.size)
        for (i in 0 until maxParts) {
            val l = leftParts.getOrNull(i)
            val r = rightParts.getOrNull(i)
            if (l == null && r == null) return 0
            if (l == null) return -1
            if (r == null) return 1

            val lNum = l.toIntOrNull()
            val rNum = r.toIntOrNull()
            val cmp = when {
                lNum != null && rNum != null -> lNum.compareTo(rNum)
                lNum != null -> -1
                rNum != null -> 1
                else -> l.compareTo(r, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}

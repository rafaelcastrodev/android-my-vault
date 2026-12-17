package dev.myvault.domain.repository

/** Bounds for keyset page sizes; listings never materialize a whole table. */
object PageLimits {
    const val MAX_PAGE_SIZE = 200

    fun requireValid(limit: Int) {
        require(limit in 1..MAX_PAGE_SIZE) { "Page size must be in 1..$MAX_PAGE_SIZE" }
    }
}

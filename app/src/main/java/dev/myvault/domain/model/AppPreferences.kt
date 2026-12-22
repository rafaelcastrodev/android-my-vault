package dev.myvault.domain.model

/** Time in the background before the vault locks (ADR 0019, D1). */
enum class AutoLockTimeout(
    val delayMs: Long,
) {
    IMMEDIATE(0),
    SECONDS_30(30_000),
    MINUTE_1(60_000),
    MINUTES_5(300_000),
    ;

    companion object {
        val DEFAULT = IMMEDIATE
    }
}

/** Preferences kept in the encrypted database (ADR 0019, D2); nothing private. */
data class AppPreferences(
    val autoLock: AutoLockTimeout = AutoLockTimeout.DEFAULT,
    val galleryOrder: SortOrder = SortOrder.NEWEST_FIRST,
) {
    companion object {
        val DEFAULT = AppPreferences()
    }
}

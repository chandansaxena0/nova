package com.nova.assistant

/**
 * Zero-Obstruction Stealth Overlay Policy (Nova v21.0 Apex):
 * - Completely eliminates floating live speech bubbles and top status bar banners (`AUTOPILOT` / `LIVE CONTROL` pills)
 *   so 100% of underlying apps remain unobstructed at all times.
 * - Keeps ONLY ultra-thin 3dp outer EdgeGlow, fading 600ms White Pointer Cursor, tiny 28dp corner Stop dot,
 *   and mandatory human-input popups strictly for OTP input or Payment/UPI Hard-Stop.
 */
object StealthOverlayPolicy {

    enum class OverlayModalKind {
        NONE,
        OTP_INPUT,
        PAYMENT_HARD_STOP
    }

    const val MAX_EDGE_GLOW_DP: Float = 3.0f
    const val CURSOR_IDLE_FADE_MS: Long = 600L
    const val STOP_DOT_SIZE_DP: Int = 28

    /** Floating commentary bubbles are disabled during automation so screen content stays 100% visible. */
    fun shouldShowLiveBubbleCard(): Boolean = false

    /** Top-of-screen status banners/pills are completely removed in v21.0 Apex. */
    fun shouldShowTopStatusBanner(): Boolean = false

    /** Pop-up modals are permitted ONLY when human input (OTP) or payment safety hard-stop is mandatory. */
    fun shouldShowModal(kind: OverlayModalKind): Boolean =
        kind == OverlayModalKind.OTP_INPUT || kind == OverlayModalKind.PAYMENT_HARD_STOP
}

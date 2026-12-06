package io.github.nanomuse.cloud

import android.content.Context
import java.util.Locale

/**
 * BYOK Privacy Edition: always global, no mainland China routing or region checks.
 */
object Region {
    const val CN = "cn"

    fun mainland(context: Context): Boolean = false

    fun simplifiedChinese(locale: Locale): Boolean = false
}

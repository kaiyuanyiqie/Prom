package org.freeway.share.core

import android.app.Activity
import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.annotation.StyleRes
import androidx.annotation.StringRes
import org.freeway.share.R

/** One selectable color palette. Swatch colors mirror the theme resources. */
data class Palette(
    val id: String,
    @StringRes val nameRes: Int,
    @StyleRes val themeRes: Int,
    @ColorInt val gradientStart: Int,
    @ColorInt val gradientMid: Int,
    @ColorInt val gradientEnd: Int,
    @ColorInt val accentDark: Int
)

/**
 * Palette switching: the choice is stored in preferences and applied as
 * an activity theme before setContentView. Layouts only reference the
 * hs* theme attributes, so a switch recolors everything and moves
 * nothing. The default palette is the original teal brand set.
 */
object ThemeManager {
    private const val PREFS = "hotshare_theme"
    private const val KEY_PALETTE = "palette_id"

    val palettes: List<Palette> = listOf(
        Palette(
            "teal", R.string.theme_name_teal, R.style.Theme_HotShare,
            0xFF34D399.toInt(), 0xFF2DD4BF.toInt(), 0xFF06B6D4.toInt(), 0xFF089E83.toInt()
        ),
        Palette(
            "blue", R.string.theme_name_blue, R.style.Theme_HotShare_Blue,
            0xFF38BDF8.toInt(), 0xFF3B82F6.toInt(), 0xFF6366F1.toInt(), 0xFF1B78D6.toInt()
        ),
        Palette(
            "rose", R.string.theme_name_rose, R.style.Theme_HotShare_Rose,
            0xFFFFB3C7.toInt(), 0xFFFB7185.toInt(), 0xFFE75480.toInt(), 0xFFD63D68.toInt()
        ),
        Palette(
            "sunset", R.string.theme_name_sunset, R.style.Theme_HotShare_Sunset,
            0xFFFBBF24.toInt(), 0xFFFB923C.toInt(), 0xFFF43F5E.toInt(), 0xFFDE6A12.toInt()
        ),
        Palette(
            "violet", R.string.theme_name_violet, R.style.Theme_HotShare_Violet,
            0xFFC4B5FD.toInt(), 0xFFA78BFA.toInt(), 0xFF6366F1.toInt(), 0xFF7440E0.toInt()
        ),
        Palette(
            "deepnight", R.string.theme_name_deepnight, R.style.Theme_HotShare_DeepNight,
            0xFF0D9488.toInt(), 0xFF14B8A6.toInt(), 0xFF0E7490.toInt(), 0xFF2DD4BF.toInt()
        )
    )

    fun current(context: Context): Palette {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PALETTE, palettes[0].id)
        return palettes.firstOrNull { it.id == id } ?: palettes[0]
    }

    fun select(context: Context, palette: Palette) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PALETTE, palette.id)
            .apply()
    }

    /** Call as the first line after super.onCreate, before setContentView. */
    fun applyTheme(activity: Activity) {
        activity.setTheme(current(activity).themeRes)
    }
}

/** Resolve a theme color attribute against this context's current theme. */
@ColorInt
fun Context.themeColor(@AttrRes attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}

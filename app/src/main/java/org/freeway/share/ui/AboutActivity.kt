package org.freeway.share.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.freeway.share.R
import org.freeway.share.core.ThemeManager
import org.freeway.share.core.themeColor
import org.freeway.share.core.RemoteConfig

/**
 * About page: fixed facts (author, email, version) plus a remote area and
 * a sponsor list that only appear when the remote configuration fills
 * them — otherwise they leave no trace.
 */
class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_about)

        val versionText = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            "v${info.versionName}"
        } catch (e: Exception) {
            ""
        }
        findViewById<TextView>(R.id.aboutVersion).text = versionText

        findViewById<TextView>(R.id.aboutEmail).setOnClickListener {
            try {
                startActivity(
                    Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${getString(R.string.about_email)}"))
                )
            } catch (e: Exception) {
                // no mail app installed: nothing to do
            }
        }
        renderRemote()
        renderThemes()
    }

    /**
     * Palette picker: one gradient swatch per palette. Picking one saves
     * the choice and restarts into the main screen so the new colors
     * apply everywhere at once; layouts are never touched.
     */
    private fun renderThemes() {
        val row = findViewById<LinearLayout>(R.id.themeRow)
        val current = ThemeManager.current(this)
        val size = (44 * resources.displayMetrics.density).toInt()
        for (palette in ThemeManager.palettes) {
            val selected = palette.id == current.id
            val swatch = View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(palette.gradientStart, palette.gradientMid, palette.gradientEnd)
                ).apply {
                    shape = GradientDrawable.OVAL
                    if (selected) setStroke(
                        (3 * resources.displayMetrics.density).toInt(),
                        palette.accentDark
                    )
                }
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            }
            val label = TextView(this).apply {
                text = this@AboutActivity.getString(palette.nameRes)
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, 0)
                setTextColor(
                    themeColor(
                        if (selected) R.attr.hsAccentDark else R.attr.hsTextSecondary
                    )
                )
                if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
                addView(swatch)
                addView(label)
                setOnClickListener {
                    if (!selected) {
                        ThemeManager.select(this@AboutActivity, palette)
                        val intent = Intent(this@AboutActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TASK
                        }
                        startActivity(intent)
                    }
                }
            }
            row.addView(item)
        }
    }

    private fun renderRemote() {
        val remoteBox = findViewById<LinearLayout>(R.id.aboutRemote)
        val extra = RemoteConfig.aboutExtra
        if (extra == null || extra.isEmpty()) {
            remoteBox.visibility = View.GONE
        } else {
            remoteBox.visibility = View.VISIBLE
            remoteBox.removeAllViews()
            for (paragraph in extra.paragraphs) {
                remoteBox.addView(TextView(this).apply {
                    text = paragraph
                    setTextColor(themeColor(R.attr.hsTextPrimary))
                    textSize = 14f
                    setLineSpacing(0f, 1.4f)
                    setPadding(0, 0, 0, 10)
                })
            }
            for (link in extra.links) {
                remoteBox.addView(TextView(this).apply {
                    text = link.text
                    setTextColor(themeColor(R.attr.hsAccentDark))
                    textSize = 14f
                    setPadding(0, 4, 0, 4)
                    setOnClickListener {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
                        } catch (e: Exception) {
                            // ignore bad remote links
                        }
                    }
                })
            }
        }

        val sponsorsBox = findViewById<LinearLayout>(R.id.sponsorsBox)
        val sponsorsList = findViewById<LinearLayout>(R.id.sponsorsList)
        val sponsors = RemoteConfig.sponsors
        if (sponsors.isEmpty()) {
            sponsorsBox.visibility = View.GONE
        } else {
            sponsorsBox.visibility = View.VISIBLE
            sponsorsList.removeAllViews()
            for (sponsor in sponsors) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 10, 0, 2)
                }
                row.addView(TextView(this).apply {
                    text = sponsor.name
                    setTextColor(themeColor(R.attr.hsTextPrimary))
                    textSize = 15f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                val note = sponsor.note.ifEmpty { getString(R.string.sponsor_note_empty) }
                row.addView(TextView(this).apply {
                    text = note
                    setTextColor(themeColor(R.attr.hsTextSecondary))
                    textSize = 13f
                })
                if (sponsor.url.isNotEmpty()) {
                    row.setOnClickListener {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sponsor.url)))
                        } catch (e: Exception) {
                            // ignore bad remote links
                        }
                    }
                }
                sponsorsList.addView(row)
            }
        }
    }
}

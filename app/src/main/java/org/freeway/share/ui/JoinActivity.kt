package org.freeway.share.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.freeway.share.R
import org.freeway.share.core.ThemeManager

/**
 * "Join a friend's share" — placeholder for this phase. The join-by-scan
 * flow lands in the next phase; for now the page explains the manual way.
 */
class JoinActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_join)
    }
}

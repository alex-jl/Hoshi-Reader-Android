package moe.antimony.hoshi.features.samazama

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import moe.antimony.hoshi.features.sync.GoogleDriveBrowserAuthActivity

/** Receives `hoshi://samazama/oauth` and hands it to the waiting browser-tab Activity. */
class SamazamaOAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, GoogleDriveBrowserAuthActivity::class.java)
                .setData(intent.data)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}

package dev.groove.navidrome

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.groove.navidrome.ui.GrooveApp
import dev.groove.navidrome.ui.GrooveModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: GrooveModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GrooveApp(model) }
        if (savedInstanceState == null) playFromIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                groove.settings.server.value?.let { groove.offline.resumePending(it) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        playFromIntent(intent)
    }

    private fun playFromIntent(intent: Intent) {
        if (intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            model.playFromSearch(intent.getStringExtra(SearchManager.QUERY).orEmpty())
        }
    }
}

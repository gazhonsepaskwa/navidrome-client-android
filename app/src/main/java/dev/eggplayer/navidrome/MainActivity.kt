package dev.eggplayer.navidrome

import android.app.SearchManager
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.eggplayer.navidrome.data.PodcastNotifications
import dev.eggplayer.navidrome.data.ThemeMode
import dev.eggplayer.navidrome.ui.EggPlayerApp
import dev.eggplayer.navidrome.ui.EggPlayerModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: EggPlayerModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val motion = EggPlayerMotionScale(this)
        val root = ComposeView(this)
        root.setParentCompositionContext(root.createLifecycleAwareWindowRecomposer(motion, lifecycle))
        root.setContent { EggPlayerApp(model) }
        setContentView(root)
        if (savedInstanceState == null) playFromIntent(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                appGraph.refreshSharedQueue.tryEmit(Unit)
                appGraph.settings.server.value?.let { appGraph.offline.resumePending(it) }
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
        } else if (intent.action == PodcastNotifications.OPEN_SHOW) {
            val account = intent.getStringExtra(PodcastNotifications.ACCOUNT)
            val show = intent.getStringExtra(PodcastNotifications.SHOW)
            if (account == appGraph.settings.server.value?.key && account != null &&
                show != null && show.length == 64 && show.all { it in '0'..'9' || it in 'a'..'f' }) {
                model.openPodcast(account, show)
            }
        }
    }
}

private class EggPlayerMotionScale(activity: MainActivity) : MotionDurationScale, DefaultLifecycleObserver {
    private val resolver = activity.contentResolver
    private var systemScale by mutableFloatStateOf(readSystemScale())
    private var ink by mutableStateOf(activity.appGraph.settings.preferences.value.theme == ThemeMode.Ink)

    override val scaleFactor: Float get() = if (ink) systemScale * 0.5f else systemScale

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            systemScale = readSystemScale()
        }
    }

    init {
        activity.lifecycle.addObserver(this)
        activity.lifecycleScope.launch {
            activity.appGraph.settings.preferences.collect { ink = it.theme == ThemeMode.Ink }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        systemScale = readSystemScale()
    }

    override fun onStop(owner: LifecycleOwner) {
        resolver.unregisterContentObserver(observer)
    }

    private fun readSystemScale() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}

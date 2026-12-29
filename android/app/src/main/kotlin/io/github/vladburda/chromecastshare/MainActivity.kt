package io.github.vladburda.chromecastshare

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.mediarouter.app.MediaRouteDialogFactory
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import io.github.vladburda.chromecastshare.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The only screen. Starting takes three steps: TV box, permissions, consent to the capture. */
class MainActivity : AppCompatActivity() {
    private lateinit var views: ActivityMainBinding
    private lateinit var router: MediaRouter
    private val settings by lazy { Settings(this) }
    private var cast: CastContext? = null
    private var castFailed = false
    private var connecting: Job? = null

    /** True between a press on Share and the moment a TV box is connected. */
    private var shareWhenConnected = false

    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(
            CastMediaControlIntent.categoryForCast(
                CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID,
            ),
        )
        .build()
    private val discovery = object : MediaRouter.Callback() {}

    private val askPermissions = registerForActivityResult(RequestMultiplePermissions()) { connect() }

    private val askConsent = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            ShareService.start(this, result)
        } else {
            cast?.sessionManager?.endCurrentSession(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        router = MediaRouter.getInstance(this)

        views.sound.isChecked = settings.sound
        views.mutePhone.isChecked = settings.mutePhone
        views.sound.setOnCheckedChangeListener { _, on ->
            settings.sound = on
            render(ShareState.current.value)
        }
        views.mutePhone.setOnCheckedChangeListener { _, on -> settings.mutePhone = on }
        views.share.setOnClickListener { toggle() }

        CastContext.getSharedInstance(this, ContextCompat.getMainExecutor(this))
            .addOnSuccessListener(this) { context ->
                cast = context
                CastButtonFactory.setUpMediaRouteButton(applicationContext, views.castButton)
                context.sessionManager.addSessionManagerListener(castListener, CastSession::class.java)
                render(ShareState.current.value)
                val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
                if (savedInstanceState == null && !fromRecents && intent.action == ACTION_SHARE) share()
            }
            .addOnFailureListener(this) {
                castFailed = true
                render(ShareState.current.value)
            }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { ShareState.current.collect(::render) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_SHARE && ShareState.current.value is ShareState.Idle) share()
    }

    override fun onStart() {
        super.onStart()
        router.addCallback(selector, discovery, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
    }

    override fun onStop() {
        router.removeCallback(discovery)
        super.onStop()
    }

    override fun onDestroy() {
        cast?.sessionManager?.removeSessionManagerListener(castListener, CastSession::class.java)
        super.onDestroy()
    }

    private fun toggle() {
        if (ShareState.current.value is ShareState.Idle) share() else ShareService.stop(this)
    }

    private fun share() {
        if (cast == null) return
        val wanted = buildList {
            if (settings.sound) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Refusing is fine: sharing then works without sound or without the notification.
        if (wanted.isEmpty()) connect() else askPermissions.launch(wanted.toTypedArray())
    }

    private fun connect() {
        if (cast?.sessionManager?.currentCastSession?.isConnected == true) return requestCapture()
        shareWhenConnected = true
        connecting?.cancel()
        connecting = lifecycleScope.launch {
            val last = settings.lastRoute?.let { findRoute(it) }
            if (last != null) router.selectRoute(last) else chooseTv()
        }
    }

    /** The search for boxes has often only just begun, so give the last one a moment. */
    private suspend fun findRoute(id: String): MediaRouter.RouteInfo? {
        repeat(SEARCH_STEPS) {
            router.routes.firstOrNull { it.id == id && it.isEnabled && it.matchesSelector(selector) }
                ?.let { return it }
            delay(SEARCH_STEP_MS)
        }
        return null
    }

    private fun chooseTv() {
        if (supportFragmentManager.isStateSaved) return
        MediaRouteDialogFactory.getDefault().onCreateChooserDialogFragment()
            .also { it.routeSelector = selector }
            .show(supportFragmentManager, "tv")
    }

    private fun requestCapture() {
        shareWhenConnected = false
        val manager = getSystemService(MediaProjectionManager::class.java)
        askConsent.launch(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // Offer the whole screen only. Otherwise Android suggests sharing a single app.
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            },
        )
    }

    private val castListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = connected()
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connected()

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            shareWhenConnected = false
            settings.lastRoute = null // choose again next time
            ShareState.set(ShareState.Idle(getString(R.string.error_connect)))
        }

        override fun onSessionEnded(session: CastSession, error: Int) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    private fun connected() {
        settings.lastRoute = router.selectedRoute.id
        if (shareWhenConnected) requestCapture()
    }

    private fun render(state: ShareState) {
        val idle = state is ShareState.Idle
        views.share.isEnabled = cast != null
        views.share.setText(if (idle) R.string.share else R.string.stop)
        views.sound.isEnabled = idle
        views.mutePhone.isEnabled = idle && settings.sound
        views.progress.isVisible = state is ShareState.Starting
        views.status.text = when {
            castFailed -> getString(R.string.error_play_services)
            state is ShareState.Idle -> state.message ?: getString(R.string.ready)
            state is ShareState.Live && state.withSound -> getString(R.string.sharing, state.device)
            state is ShareState.Live -> getString(R.string.sharing_silent, state.device)
            else -> getString(R.string.connecting)
        }
    }

    companion object {
        const val ACTION_SHARE = "io.github.vladburda.chromecastshare.SHARE"
        private const val SEARCH_STEPS = 12
        private const val SEARCH_STEP_MS = 250L
    }
}

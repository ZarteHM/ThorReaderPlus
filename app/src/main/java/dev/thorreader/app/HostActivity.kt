package dev.thorreader.app

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.thorreader.app.ui.HostActions
import dev.thorreader.app.ui.LocalHost
import dev.thorreader.app.ui.PhysicalScreen
import kotlinx.coroutines.launch

/**
 * Shared base of the two activities. [screen] is the physical screen this activity's own
 * window is on. Subclasses decide in [reconcile] whether they should be running at all for the
 * current mode and whether the bottom-screen Presentation is needed.
 */
abstract class HostActivity : ComponentActivity(), HostActions {

    protected val app: ThorApp get() = ThorApp.instance
    abstract val screen: Screen
    protected open val passive: Boolean get() = false

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach(::persist)
        app.importer.importFiles(uris)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@registerForActivityResult
        persist(uri)
        // Write access too: "Remove finished" may delete finished volumes there (when allowed).
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        app.settings.addWatchedFolder(uri.toString()) // kept up to date from now on
        app.importer.importFolder(uri)
    }

    /** Who asked for the picture being picked (Edit info's cover / spine / back). */
    private var onImage: ((Uri) -> Unit)? = null
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = onImage
        onImage = null
        if (uri != null) cb?.invoke(uri)
    }

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) app.backupModel.save(uri)
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.backupModel.read(uri)
    }

    /** Which row of "To finish the restore" the folder is for (kept if Android closes us meanwhile). */
    private var restoreFolderFor: String? = null
    private val pickRestoreTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val source = restoreFolderFor ?: return@registerForActivityResult
        restoreFolderFor = null
        uri ?: return@registerForActivityResult
        persist(uri)
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        app.backupModel.folderGiven(source, uri)
    }

    private val automaticFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.automatic.choose(uri)
    }

    private val notebookFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { app.notebook.export.chosen(it) }

    override fun pickNotebookFolder() = notebookFolder.launch(null)
    override fun pickAutomaticFolder() = automaticFolder.launch(null)
    override fun pickBackupToWrite(name: String) = saveBackup.launch(name)
    override fun pickBackupToRead() = openBackup.launch(arrayOf("*/*"))
    override fun pickRestoreFolder(source: String, start: Uri?) {
        restoreFolderFor = source
        pickRestoreTree.launch(start)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("restore_folder_for", restoreFolderFor)
    }

    /** Android 13+: showing download progress in a notification (asked once, first download). */
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Log.i(TAG, "Notifications ${if (granted) "allowed" else "refused"}")
    }

    override fun pickImage(onPicked: (Uri) -> Unit) {
        onImage = onPicked
        pickImage.launch(arrayOf("image/*"))
    }

    private fun persist(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .onFailure { Log.w(TAG, "Could not keep permission for ${uri.lastPathSegment?.substringAfterLast('/')}", it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(dev.thorreader.app.opds.Downloads.EXTRA_OPEN, false)) app.downloads.screenOpen = true
    }

    override fun pickFiles() = pickFiles.launch(arrayOf("*/*"))
    override fun pickFolder() = pickFolder.launch(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreFolderFor = savedInstanceState?.getString("restore_folder_for")
        if (alreadyOpen()) {
            Log.i(TAG, "${javaClass.simpleName} is already open in this task: showing that one")
            finish()
            return
        }
        live.add(this)
        // Opened from the download notification: show the Downloads screen.
        if (intent?.getBooleanExtra(dev.thorreader.app.opds.Downloads.EXTRA_OPEN, false) == true) app.downloads.screenOpen = true
        window.prefer60Hz(display)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            CompositionLocalProvider(LocalHost provides this) { InAppLanguage { HostContent() } }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFinishing) {
                    Log.w(TAG, "Back ignored: ${javaClass.simpleName} is finishing (screen handover)")
                    return
                }
                if (!app.handleBack(this@HostActivity.javaClass.simpleName)) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow {
                    listOf(
                        app.settings.mode, app.settings.readingPanel, app.settings.topReadingPanel, app.controlsFreed, app.topControlsAsked, app.bookAnimStarting, app.bottomFallback, app.typing, app.bookAnim, app.inspecting, app.displaysChanged,
                        app.session, app.recapDays, app.session?.panels?.on, app.session?.marksPanel?.open, app.settings.bookCard, app.card.ready, app.cardYield.yielded, app.lookUpOut,
                    )
                }.collect { reconcile() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow { app.keepScreenOn }.collect { window.keepScreenOn(it) }
            }
        }
        Log.i(TAG, "${javaClass.simpleName} created on display ${display?.displayId}")
    }

    @Composable
    protected open fun HostContent() = PhysicalScreen(screen)

    /** Back from the app that was given words: the pages take their screen again. */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity && !passive) {
            app.lookingUp(false)
            app.session?.listen?.appBack()
        }
    }

    override fun onStart() {
        super.onStart()
        // Each time, not once: another copy may have had them meanwhile.
        if (!passive) app.windows[screen] = window // for the book open / close snapshots
        app.askNotifications = { runCatching { askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) } }
        app.refreshScreens()
        app.onHostStart(javaClass.simpleName)
    }

    override fun onDestroy() {
        live.remove(this)
        if (app.windows[screen] === window) app.windows.remove(screen)
        super.onDestroy()
    }

    companion object {
        /** Every host activity that exists now (main thread only). */
        private val live = LinkedHashSet<HostActivity>()

        /**
         * An instance of [cls] other than [except] is alive and not finishing: launching another
         * would stack a second copy (e.g. the app icon tapped on the top screen in Mode 4).
         */
        fun running(cls: Class<*>, except: HostActivity): Boolean =
            live.any { it !== except && it.javaClass == cls && !it.isFinishing }

        internal fun bottomHidden() {
            live.filterIsInstance<MainActivity>().forEach { it.readerHidden() }
        }

        /** The activity the user is looking at (to open Android's own windows on its screen), or null when hidden. */
        fun front(): HostActivity? =
            live.filter { !it.isFinishing && !it.passive && it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }.maxByOrNull { it.lifecycle.currentState }
    }

    override fun onStop() {
        app.onHostStop(javaClass.simpleName)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        app.updates.resumed()
    }

    private val rightStick = rightStickFor(::dispatchKeyEvent)

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        rightStick.motion(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) rightStick.release()
        if (passive) return
        if (hasFocus) hideSystemBars() else app.stopRepeating()
    }

    /** Nothing is over it: not even a window of Android's. */
    val inFront: Boolean get() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    override fun onPause() {
        if (!passive) app.stopRepeating() // a held button's release may never reach us now
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (app.screenSaverTakesKey(event)) return true // black screens: this button only wakes them
        app.userActive()
        return app.handleKey(event) || super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (passive) return super.dispatchTouchEvent(ev)
        if (app.screenSaverTakesTouch(ev)) return true // black screens: this touch only wakes them
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) app.userActive()
        if (app.recapTakesTouch(screen, ev.actionMasked)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** This one was started over another copy of itself, which should show instead. */
    protected open fun alreadyOpen(): Boolean = false

    /** Called whenever the mode changes while this activity is visible. */
    protected abstract fun reconcile()

    /** Start [cls] on [displayId] in its own task. Returns false if Android doesn't allow it. */
    protected fun launchOnDisplay(cls: Class<*>, displayId: Int): Boolean {
        val intent = Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val am = getSystemService(ActivityManager::class.java)
        val allowed = runCatching { am.isActivityStartAllowedOnDisplay(this, displayId, intent) }.getOrDefault(false)
        if (!allowed) {
            Log.w(TAG, "Android says ${cls.simpleName} may not start on display $displayId")
            return false
        }
        return try {
            startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
            Log.i(TAG, "Launched ${cls.simpleName} on display $displayId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Launching ${cls.simpleName} on display $displayId failed", e)
            false
        }
    }
}

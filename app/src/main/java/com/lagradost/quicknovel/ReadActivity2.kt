package com.lagradost.quicknovel

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.Voice
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.animation.doOnEnd
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jaredrummler.android.colorpicker.ColorPickerDialog
import com.jaredrummler.android.colorpicker.ColorPickerDialogListener
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.TTSNotifications.TTS_NOTIFICATION_ID
import com.lagradost.quicknovel.databinding.ChapterSelectDialogSearchBinding
import com.lagradost.quicknovel.databinding.ReadBottomSettingsBinding
import com.lagradost.quicknovel.databinding.ReadMainBinding
import com.lagradost.quicknovel.databinding.ReaderContentBinding
import com.lagradost.quicknovel.databinding.SingleOverscrollChapterBinding
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.observe
import com.lagradost.quicknovel.mvvm.observeNullable
import com.lagradost.quicknovel.ui.CONFIG_COLOR
import com.lagradost.quicknovel.ui.CONFIG_FONT
import com.lagradost.quicknovel.ui.CONFIG_FONT_BOLD
import com.lagradost.quicknovel.ui.OrientationType
import com.lagradost.quicknovel.ui.ReadingType
import com.lagradost.quicknovel.ui.ScrollIndex
import com.lagradost.quicknovel.ui.ScrollVisibilityIndex
import com.lagradost.quicknovel.ui.ScrollVisibilityItem
import com.lagradost.quicknovel.ui.TextAdapter
import com.lagradost.quicknovel.ui.TextConfig
import com.lagradost.quicknovel.ui.TextVisualLine
import com.lagradost.quicknovel.ui.ViewHolderState
import com.lagradost.quicknovel.ui.compose.lector.LectorActions
import com.lagradost.quicknovel.ui.compose.lector.LectorScreen
import com.lagradost.quicknovel.ui.compose.QuickNovelTheme
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.UIHelper.getStatusBarHeight
import com.lagradost.quicknovel.util.UIHelper.systemFonts
import com.lagradost.quicknovel.util.toPx
import java.lang.Integer.max
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlin.properties.Delegates

/**
 * Lector. La Activity conserva TODA la lógica (TTS con resaltado, scroll exacto, marcadores,
 * traducción, statics, servicios); solo la UI cambió a Compose:
 *
 *  - ZONA DE TEXTO (RecyclerView + TextAdapter + renderer TTS + spans + ReaderMark): intacta,
 *    vive en reader_content.xml inflado dentro de un AndroidView de Compose (ver
 *    [inflateReaderContent]).
 *  - Toolbar, menú inferior, overlays de estado y panel de ajustes: Compose
 *    (ui/compose/lector/LectorScreen.kt y compañeros).
 *  - Menú lateral de términos sin traducir: sigue siendo el componente legacy
 *    [UntranslatedTermsDrawer], que necesita un ReadMainBinding completo; por eso read_main.xml
 *    se infla detached y solo sus capas (drawer, píldora de búsqueda, Sustituir a pantalla
 *    completa) se re-parentan a [drawerOverlayHost], colocado encima de la UI Compose.
 */
class ReadActivity2 : AppCompatActivity(), ColorPickerDialogListener, LectorActions {
    companion object {
        private var _readActivity: WeakReference<ReadActivity2>? = null
        var readActivity
            get() = _readActivity?.get()
            private set(value) {
                _readActivity = WeakReference(value)
            }
    }

    // ------------------------------------------------------------------
    // Estado compartido con Compose
    // ------------------------------------------------------------------

    /** Texto de la batería: lo escribe el receptor y lo aplica la zona legacy vía Compose. */
    val batteryText = mutableStateOf("")

    // ------------------------------------------------------------------
    // Zona de contenido legacy (reader_content.xml dentro de un AndroidView)
    // ------------------------------------------------------------------

    /** Binding de reader_content.xml; null hasta que Compose compone el AndroidView. */
    var contentBinding: ReaderContentBinding? = null
        private set

    /** El RecyclerView del texto; null mientras Compose no haya inflado la zona. */
    private val realText: RecyclerView?
        get() = contentBinding?.realText

    /**
     * Binding legacy inflado SOLO como host del menú de términos sin traducir
     * ([UntranslatedTermsDrawer] pide un ReadMainBinding). Las vistas de contenido de este
     * binding quedan sin usar; las capas del drawer se re-parentan a [drawerOverlayHost].
     */
    private lateinit var binding: ReadMainBinding

    /** Host transparente sobre la UI Compose con las capas del drawer legacy. */
    private lateinit var drawerOverlayHost: FrameLayout

    /** Altura actual de la barra inferior Compose, para colocar la píldora de búsqueda. */
    private var bottomBarHeightPx = 0

    private val viewModel: ReadActivityViewModel by viewModels()

    /** Lets other screens (e.g. the library's mini-player) reach this reader's TTS controls
     * without holding a direct/strong reference to the Activity itself. */
    fun activeViewModel(): ReadActivityViewModel? = if (this.isDestroyed) null else viewModel

    override fun onColorSelected(dialog: Int, color: Int) {
        when (dialog) {
            0 -> setBackgroundColor(color)
            1 -> setTextColor(color)
        }
    }

    private fun setBackgroundColor(color: Int) {
        viewModel.backgroundColor = color
    }

    private fun setTextColor(color: Int) {
        viewModel.textColor = color
    }

    override fun onDialogDismissed(dialog: Int) {
        // los círculos de color de la pestaña Texto reaccionan solos (estado Compose)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            exitReader()
            return true
        }
        if ((keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP)) return false

        // if we have the bottom bar up then we ignore the override functionality
        if (viewModel.bottomVisibility.isInitialized && viewModel.bottomVisibility.value == true) return false

        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (viewModel.isTTSRunning()) {
                    viewModel.forwardsTTS()
                    return true
                } else if (viewModel.scrollWithVolume) {
                    val bottomY = getBottomY()
                    val lines = getAllLines()
                    val line = lines.firstOrNull {
                        it.bottom >= bottomY
                    } ?: lines.lastOrNull() ?: return true
                    realText?.scrollBy(0, line.top - getTopY())

                    return true
                }
            }

            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (viewModel.isTTSRunning()) {
                    viewModel.backwardsTTS()
                    return true
                } else if (viewModel.scrollWithVolume) {
                    realText?.scrollBy(0, getTopY() - getBottomY())
                    realText?.post {
                        val lines = getAllLines()
                        val topY = getTopY()
                        val line = lines.firstOrNull {
                            it.top >= topY
                        } ?: return@post
                        realText?.scrollBy(0, line.top - getTopY())
                    }

                    return true
                }
            }
        }

        return false
    }

    private fun kill() {
        with(NotificationManagerCompat.from(this)) { // KILLS NOTIFICATION
            cancel(TTS_NOTIFICATION_ID)
        }
        finish()
    }

    /** Leaves the reader screen. While TTS is playing or paused we don't want to kill it just
     * because the user wants to browse the library, so instead of finishing this Activity (which
     * would tear down the TTS session) we bring the library back to the front and leave this
     * Activity alive in the background, still running TTS. If TTS isn't active this behaves
     * exactly like before: close the reader. */
    override fun exitReader() {
        if (viewModel.currentTTSStatus != TTSHelper.TTSStatus.IsStopped) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
            )
        } else {
            kill()
        }
    }

    val mBatInfoReceiver: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctxt: Context?, intent: Intent) {
            val batteryPct: Float = run {
                val level: Int = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale: Int = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                level * 100 / scale.toFloat()
            }
            batteryText.value =
                this@ReadActivity2.getString(R.string.battery_format)
                    .format(batteryPct.toInt())
        }
    }

    private fun registerBattery() {
        this.registerReceiver(mBatInfoReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    fun parseAction(input: TTSHelper.TTSActionType): Boolean {
        return viewModel.parseAction(input)
    }

    private lateinit var textAdapter: TextAdapter
    private lateinit var textLayoutManager: LinearLayoutManager

    /** Menú lateral con los términos sin traducir del capítulo actual (swipe izquierda→derecha). */
    private lateinit var untranslatedDrawer: UntranslatedTermsDrawer

    // inicio del gesto en curso, para detectar el deslizamiento horizontal
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeStartTime = 0L

    /** Distancia mínima (en px) para que un deslizamiento a la derecha abra el menú. */
    private val swipeMinDistance = 90.toPx

    private fun transformIndexToScrollVisibilityItem(adapterPosition: Int): ScrollVisibilityItem {
        return ScrollVisibilityItem(
            adapterPosition = adapterPosition,
            viewHolder = realText?.findViewHolderForAdapterPosition(adapterPosition),
        )
    }

    private fun getTopY(): Int {
        val content = contentBinding ?: return 0
        val outLocation = IntArray(2)
        content.readTopItem.getLocationInWindow(outLocation)
        val (_, topY) = outLocation
        return topY + content.realText.paddingTop
    }

    private fun getBottomY(): Int {
        val content = contentBinding ?: return 0
        val outLocation = IntArray(2)
        content.readBottomItem.getLocationInWindow(outLocation)
        val (_, bottomY) = outLocation
        return bottomY - max(
            content.realText.paddingBottom,
            if (viewModel.showTime || viewModel.showBattery) content.readOverlay.height else 0
        )
    }

    /**

    ________________
    [ hello ]
    -- screen cut --
    [ world ]
    [ ! ]
    [ From kotlin ]
    ________________

    here the first index of "world" would be stored as it is the first whole line visible,
    while "hello" would be stored as the first invisible line, this is used to scroll the exact char
    you are on. so while rotating you would rotate to the first line that contains "world"

    This is also used for TTS because TTS *must* start at the first visible whole sentence,
    so in this case it would start at "From kotlin" because hello is not visible.
     */

    private fun getAllLines(): ArrayList<TextVisualLine> {
        val lines: ArrayList<TextVisualLine> = arrayListOf()

        for (i in textLayoutManager.findFirstVisibleItemPosition()..textLayoutManager.findLastVisibleItemPosition()) {
            lines.addAll(textAdapter.getLines(transformIndexToScrollVisibilityItem(i)))
        }
        return lines
    }

    private fun postLines(lines: ArrayList<TextVisualLine>) {
        if (lines.isEmpty()) {
            return
        }

        val topY = getTopY()
        val bottomY = getBottomY()

        viewModel.onScroll(
            ScrollVisibilityIndex(
                firstInMemory = lines.first(),
                lastInMemory = lines.last(),
                firstFullyVisible = lines.firstOrNull {
                    it.top >= topY
                },
                firstFullyVisibleUnderLine = lines.firstOrNull {
                    it.top >= topBarHeight
                },
                lastHalfVisible = lines.firstOrNull {
                    it.bottom >= bottomY
                },
            )
        )
    }

    fun onScroll() {
        postLines(getAllLines())
    }

    private var cachedChapter: List<SpanDisplay> = emptyList()
    private fun scrollToDesired() {
        val desired: ScrollIndex = viewModel.desiredIndex ?: return
        scrollToScrollIndex(desired)
    }

    /** Scroll exacto a un punto del capítulo (la misma maquinaria que usan TTS y la rotación). */
    private fun scrollToScrollIndex(desired: ScrollIndex) {
        val adapterPosition =
            cachedChapter.indexOfFirst { display -> display.index == desired.index && display.innerIndex == desired.innerIndex }
        if (adapterPosition == -1) return

        //val offset = 7.toPx
        textLayoutManager.scrollToPositionWithOffset(adapterPosition, 1)

        // don't inner-seek if zero because that is chapter break
        if (desired.innerIndex == 0) return

        realText?.post {
            getAllLines().also { postLines(it) }.firstOrNull { line ->
                line.index == desired.index && line.endChar >= desired.char
            }?.let { line ->
                realText?.scrollBy(0, line.top - getTopY())
            }
        }
    }

    var lockTop: Int? = null
    var lockBottom: Int? = null
    var currentScroll: Int = 0

    // ---- Desplazamiento automático suave siguiendo la lectura del TTS ----

    /** Animación en curso que lleva la vista hasta la frase que se está leyendo. */
    private var ttsScrollAnimator: ValueAnimator? = null

    /** Marca el scroll hecho por el propio TTS (modo continuo) para que el OnScrollListener
     *  no lo recorte contra el área bloqueada. */
    private var ttsProgrammaticScroll = false

    /** Último desplazamiento real aplicado por un scroll programático del TTS. */
    private var ttsProgrammaticLastDy = 0

    /** Bucle de fotogramas del scroll continuo ("modo cine") mientras el TTS lee. */
    private var ttsContinuousScrollRunning = false
    private var ttsLastContinuousFrame = 0L

    private val isTtsSmoothScrolling: Boolean
        get() = ttsScrollAnimator?.isRunning == true

    /** Y al que queda anclada la frase que se está leyendo: un tercio del área de lectura. */
    private fun ttsAnchorY(): Int {
        val topY = getTopY()
        val bottomY = getBottomY()
        return topY + (bottomY - topY) / 3
    }

    private fun cancelTtsScrollAnimation() {
        ttsScrollAnimator?.cancel()
        ttsScrollAnimator = null
    }

    /**
     * Anima el scroll de la zona de texto hasta haber recorrido [delta] px
     * (positivo = hacia abajo), de forma suave. La duración depende de la distancia
     * y del multiplicador de velocidad configurado en la pestaña de voz.
     */
    private fun smoothScrollTTS(delta: Int) {
        if (delta == 0) return
        cancelTtsScrollAnimation()
        val rv = realText ?: return

        val speed = viewModel.ttsScrollSpeed.coerceIn(0.25f, 3.0f)
        val duration = ((delta.absoluteValue * 1.2f).coerceIn(140f, 800f) / speed)
            .coerceAtLeast(50f)
            .toLong()

        val from = currentScroll
        val animator = ValueAnimator.ofInt(from, from + delta)
        animator.duration = duration
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { anim ->
            val dy = (anim.animatedValue as Int) - currentScroll
            if (dy != 0) {
                rv.scrollBy(0, dy)
            }
        }
        animator.doOnEnd {
            if (ttsScrollAnimator === animator) {
                ttsScrollAnimator = null
            }
        }
        ttsScrollAnimator = animator
        animator.start()
    }

    /** Arranca el bucle del scroll continuo si no está ya corriendo. */
    private fun startTTSContinuousScroll() {
        if (ttsContinuousScrollRunning) return
        val rv = realText ?: return
        ttsContinuousScrollRunning = true
        ttsLastContinuousFrame = 0L
        rv.postOnAnimation(::ttsContinuousScrollTick)
    }

    private fun stopTTSContinuousScroll() {
        ttsContinuousScrollRunning = false
        ttsLastContinuousFrame = 0L
    }

    /**
     * Scroll continuo ("modo cine"): mientras el TTS lee y nadie toca la pantalla, la vista
     * se desliza lentamente hacia abajo. La velocidad base es proporcional a la altura de la
     * pantalla y la regulan la velocidad de la voz y el slider de desplazamiento.
     */
    private fun ttsContinuousScrollTick() {
        if (!ttsContinuousScrollRunning) return
        val rv = realText ?: run {
            ttsContinuousScrollRunning = false
            return
        }

        // se detiene del todo si el TTS ya no lee o el modo continuo se apagó
        val ttsActive = viewModel.isTTSRunning() && viewModel.ttsContinuousScroll
        if (!ttsActive) {
            ttsContinuousScrollRunning = false
            return
        }

        // mientras tanto se pausa solo: usuario arrastrando, animación de acompañamiento
        // en curso, o la app en segundo plano. El bucle sigue vivo para reanudarse solo.
        val canMove = rv.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                !isTtsSmoothScrolling &&
                rv.isAttachedToWindow &&
                rv.windowVisibility == View.VISIBLE
        if (!canMove) {
            ttsLastContinuousFrame = 0L
            rv.postOnAnimation(::ttsContinuousScrollTick)
            return
        }

        val now = SystemClock.elapsedRealtime()
        val last = ttsLastContinuousFrame
        ttsLastContinuousFrame = now
        val dt = if (last == 0L) 0L else (now - last).coerceAtMost(100L)

        val pxPerSecond = rv.height * 0.015f * viewModel.ttsSpeed * viewModel.ttsScrollSpeed
        val step = (pxPerSecond * dt / 1000f).roundToInt()

        if (step > 0 && rv.canScrollVertically(1)) {
            ttsProgrammaticLastDy = 0
            ttsProgrammaticScroll = true
            rv.scrollBy(0, step)
            ttsProgrammaticScroll = false
            // el área bloqueada del TTS se desplaza junto con la vista
            lockTop = lockTop?.plus(ttsProgrammaticLastDy)
            lockBottom = lockBottom?.plus(ttsProgrammaticLastDy)
        }

        rv.postOnAnimation(::ttsContinuousScrollTick)
    }

    private fun updateTTSLine(line: TTSHelper.TTSLine?, depth: Int = 0) {
        // update the visual component
        textAdapter.updateTTSLine(line)
        val first = textLayoutManager.findFirstVisibleItemPosition()
        val last = textLayoutManager.findLastVisibleItemPosition()
        // antes se notificaba sin más; si el RecyclerView aún no tiene layout (first=-1) la
        // llamada era un no-op sobre un adapter vacío: se evita ese rango basura
        if (first >= 0 && last >= first) {
            textAdapter.notifyItemRangeChanged(first, last + 1 - first)
        }

        if (line == null) {
            lockTop = null
            lockBottom = null
            cancelTtsScrollAnimation()
            stopTTSContinuousScroll()
            return
        }

        val rv = realText ?: return
        val lines = getAllLines()
        postLines(lines)

        val top = lines.firstOrNull { it.index == line.index && it.endChar > line.startChar }
        val bottom =
            lines.firstOrNull { it.index == line.index && it.startChar <= line.endChar && line.endChar <= it.endChar }

        if (top == null || bottom == null) {
            lockTop = null
            lockBottom = null

            // this should never happened as tts line must be valid
            val innerIndex = viewModel.innerCharToIndex(line.index, line.startChar) ?: return

            // scroll to the top of that line, first search the adapter
            val adapterPosition =
                cachedChapter.indexOfFirst { display -> display.index == line.index && display.innerIndex == innerIndex }

            // if we tts out of bounds somehow? we scroll to that and refresh everything
            if (adapterPosition == -1) {
                viewModel.scrollToDesired(
                    ScrollIndex(
                        index = line.index,
                        innerIndex = innerIndex,
                        line.startChar
                    )
                )
                return
            }

            if (depth < 3) {
                textLayoutManager.scrollToPositionWithOffset(adapterPosition, 1)
                textLayoutManager.postOnAnimation {
                    updateTTSLine(line, depth = depth + 1)
                }
            }

            return
        }

        val topScroll = top.top - getTopY()
        val bottomScroll =
            bottom.bottom - getBottomY()

        // update the lock area
        if (viewModel.ttsLock) {
            lockTop = currentScroll + topScroll
            lockBottom = currentScroll + bottomScroll
        } else {
            lockTop = null
            lockBottom = null
        }

        // por si el bucle del scroll continuo se detuvo por el camino (pausa, cambio de
        // capítulo…): es idempotente, si ya está corriendo no hace nada
        if (viewModel.ttsContinuousScroll && viewModel.isTTSRunning()) {
            startTTSContinuousScroll()
        }

        // mover la vista para seguir la lectura
        if (viewModel.ttsContinuousScroll) {
            // con el scroll continuo la vista ya avanza sola: solo se rescata la frase
            // cuando ha desaparecido por completo de la pantalla
            val outOfSight = top.bottom < getTopY() || top.top > getBottomY()
            if (outOfSight) {
                if (viewModel.ttsSmoothScroll) {
                    smoothScrollTTS(top.top - ttsAnchorY())
                } else {
                    rv.scrollBy(0, topScroll)
                }
            }
        } else if (viewModel.ttsSmoothScroll) {
            // acompañar: la frase leída queda anclada a un tercio desde arriba, animado
            val anchorDelta = top.top - ttsAnchorY()
            if (anchorDelta.absoluteValue > 2) {
                smoothScrollTTS(anchorDelta)
            }
        } else if (viewModel.ttsLock) {
            // comportamiento original: salto instantáneo solo cuando la frase sale del área

            // we have reached the end, scroll to the top
            if (bottomScroll > 0) {
                rv.scrollBy(0, topScroll)
            }
            // we have scrolled up while being on top
            else if (topScroll < 0) {
                rv.scrollBy(0, topScroll)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        // we save this just in case the user fucks it up somehow
        postDesired()
        super.onConfigurationChanged(newConfig)
    }

    private fun updateOtherTextConfig(config: TextConfig) {
        // El texto de carga (loading_text) y su spinner ahora son Compose: su color sale del
        // LiveData textColorLive. Aquí solo quedan las vistas legacy del overlay inferior.
        contentBinding?.let { content ->
            config.setArgs(content.readBattery, CONFIG_FONT or CONFIG_COLOR or CONFIG_FONT_BOLD)
            config.setArgs(content.readTimeClock, CONFIG_FONT or CONFIG_COLOR or CONFIG_FONT_BOLD)
        }
    }

    private fun updatePadding() {
        val h = viewModel.paddingHorizontal.toPx
        val v = viewModel.paddingVertical.toPx
        realText?.apply {
            if (paddingLeft == h && paddingRight == h && paddingBottom == v && paddingTop == v) return
            setPadding(
                h,
                v,
                h,
                v
            )
            scrollToDesired()
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun updateTextAdapterConfig() {
        // this did not work so I just rebind everything, it does not happend often so idc
        textAdapter.notifyDataSetChanged()
        updateOtherTextConfig(textAdapter.config)
    }

    private fun postDesired() {
        val currentDesired = viewModel.desiredIndex
        (realText ?: window.decorView).post {
            viewModel.desiredIndex = currentDesired
            scrollToDesired()
            updateTTSLine(viewModel.ttsLine.value)
        }
    }

    override fun onResume() {
        viewModel.resumedApp()
        // al volver a la app, si el TTS sigue leyendo se reanuda el scroll continuo
        if (viewModel.isTTSRunning() && viewModel.ttsContinuousScroll) {
            startTTSContinuousScroll()
        }
        super.onResume()
    }

    override fun onPause() {
        viewModel.leftApp()
        super.onPause()
    }

    private fun showFonts() {
        val builder =
            AlertDialog.Builder(this, R.style.AlertDialogCustom).setView(R.layout.font_bottom_sheet)

        val dialog = builder.create()
        dialog.show()

        val res = dialog.findViewById<RecyclerView>(R.id.sort_click)!!

        val fonts = systemFonts
        val fontsList = listOf(FontFile(null)) + fonts.map { FontFile(it) }

        val currentName = getKey(EPUB_FONT) ?: ""
        val storingIndex = fontsList.indexOfFirst { (it.file?.name ?: "") == currentName }

        val adapter = FontAdapter(this, storingIndex) { file ->
            viewModel.textFont = file.file?.name ?: ""
            dialog.dismiss()
        }
        res.adapter = adapter
        adapter.submitIncomparableList(fontsList)
        res.scrollToPosition(storingIndex)
    }

    private var topBarHeight by Delegates.notNull<Int>()

    /** Tamaño del action bar del tema (antes venía del minHeight del AppBarLayout del XML). */
    private fun actionBarSizePx(): Int {
        val typedValue = TypedValue()
        val resolved = try {
            theme.resolveAttribute(androidx.appcompat.R.attr.actionBarSize, typedValue, true)
        } catch (_: Exception) {
            false
        }
        return if (resolved) {
            TypedValue.complexToDimensionPixelSize(typedValue.data, resources.displayMetrics)
        } else {
            (56f * resources.displayMetrics.density).toInt()
        }
    }

    private var currentOverScrollValue = 0.0f

    private fun setProgressOfOverscroll(index: Int, progress: Float) {
        val id = generateId(5, index, 0, 0)
        ((realText?.findViewHolderForItemId(id) as? ViewHolderState<*>)?.view as? SingleOverscrollChapterBinding)?.let {
            it.progress.max = 10000
            it.progress.progress = (progress.absoluteValue * 10000.0f).toInt()
            it.progress.alpha = if (progress.absoluteValue > 0.05f) 1.0f else 0.0f
        }
    }

    private var currentOverScroll: Float
        get() = currentOverScrollValue
        set(value) {
            currentOverScrollValue = if (viewModel.readerType != ReadingType.OVERSCROLL_SCROLL) {
                0.0f
            } else {
                val setTo = value.coerceIn(-1.0f, 1.0f)
                if (setTo == 0.0f) {
                    setProgressOfOverscroll(viewModel.currentIndex + 1, setTo)
                    setProgressOfOverscroll(viewModel.currentIndex - 1, setTo)
                    if (currentOverScrollValue > 0.9) {
                        viewModel.seekToChapter(viewModel.currentIndex - 1)
                    } else if (currentOverScrollValue < -0.9) {
                        viewModel.seekToChapter(viewModel.currentIndex + 1)
                    }
                } else {
                    setProgressOfOverscroll(
                        viewModel.currentIndex + if (setTo < 0.0f) 1 else -1,
                        setTo
                    )
                }
                setTo
            }
        }

    override fun onDestroy() {
        // si se sale del lector con el TTS activo, la frase actual queda subrayada (progreso)
        viewModel.saveTTSProgressAsUserMark()
        viewModel.stopTTS()
        cancelTtsScrollAnimation()
        stopTTSContinuousScroll()
        this.unregisterReceiver(mBatInfoReceiver)
        if (readActivity === this) {
            readActivity = null
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // onCreate
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        CommonActivity.loadThemes(this)
        super.onCreate(savedInstanceState)
        readActivity = this

        // Binding legacy del lector: SOLO como host del menú de términos sin traducir.
        // El contenido visible del capítulo vive en reader_content.xml (AndroidView Compose).
        binding = ReadMainBinding.inflate(layoutInflater)

        // IMPORTANTE el orden de registro: el dispatcher invoca los callbacks del más reciente
        // al más antiguo. El callback de salida se registra PRIMERO (como en el original) para
        // que el del drawer (registrado después) tenga prioridad cuando el menú está abierto.
        onBackPressedDispatcher.addCallback(this) {
            exitReader()
        }

        untranslatedDrawer = UntranslatedTermsDrawer(this, binding, viewModel)
        untranslatedDrawer.setup()
        // la búsqueda del panel recorre el texto mostrado, navega con el scroll exacto del
        // lector (el del TTS) y subraya las coincidencias en el texto
        untranslatedDrawer.searchTextProvider = { cachedChapter.filterIsInstance<TextSpan>() }
        untranslatedDrawer.onSearchNavigate = { scrollIndex -> scrollToScrollIndex(scrollIndex) }
        untranslatedDrawer.onSearchHighlight = { highlights, current ->
            textAdapter.updateSearchHighlights(highlights, current)
        }
        val drawerBackCallback = onBackPressedDispatcher.addCallback(this, enabled = false) {
            // con Sustituir desplegado a pantalla completa, atrás lo pliega antes de cerrar el panel
            if (!untranslatedDrawer.collapseReplace()) {
                untranslatedDrawer.close()
            }
        }
        untranslatedDrawer.onStateChanged = { open -> drawerBackCallback.isEnabled = open }

        viewModel.init(intent, this)
        topBarHeight = actionBarSizePx() + getStatusBarHeight()
        textAdapter = TextAdapter(
            viewModel,
            TextConfig(
                toolbarHeight = topBarHeight,
                // antes venía del typeface del RoundedBgTextView del read_scroll legacy (serif)
                defaultFont = Typeface.SERIF,
                textColor = viewModel.textColor,
                textSize = viewModel.textSize,
                textFont = viewModel.textFont,
                backgroundColor = viewModel.backgroundColor,
                bionicReading = viewModel.bionicReading,
                isTextSelectable = viewModel.isTextSelectable,
                verticalPadding = viewModel.textVerticalPadding,
            ).also { config ->
                updateOtherTextConfig(config)
            }
        ).apply {
            setHasStableIds(true)
        }
        textLayoutManager = LinearLayoutManager(this)

        // edge-to-edge permanente: Compose gestiona los insets con statusBarsPadding/
        // navigationBarsPadding y las barras del sistema se ocultan con el controlador de
        // insets (antes el XML alternaba setDecorFitsSystemWindows(true/false))
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // UI en Compose
        setContent {
            QuickNovelTheme {
                LectorScreen(activity = this@ReadActivity2, viewModel = viewModel)
            }
        }

        // El drawer de términos se monta encima de la UI Compose (android.R.id.content)
        setupDrawerOverlayHost()

        registerBattery()

        // ---------------- Observadores de lógica ----------------
        // (los que solo tocaban vistas del toolbar/overlays pasaron a Compose)

        observe(viewModel.paddingHorizontalLive) {
            updatePadding()
        }

        observe(viewModel.paddingVerticalLive) {
            updatePadding()
        }

        observe(viewModel.backgroundColorLive) { color ->
            contentBinding?.readOverlay?.setBackgroundColor(color)
            if (textAdapter.changeBackgroundColor(color)) {
                updateTextAdapterConfig()
            }
        }

        observe(viewModel.textVerticalPaddingLive) { padding ->
            if (textAdapter.changeTextVerticalPadding(padding)) {
                updateTextAdapterConfig()
            }
        }

        observe(viewModel.bionicReadingLive) { bionic ->
            if (textAdapter.changeBionicReading(bionic)) {
                updateTextAdapterConfig()
            }
        }
        observe(viewModel.isTextSelectableLive) { isTextSelectable ->
            if (textAdapter.changeTextSelectable(isTextSelectable)) {
                updateTextAdapterConfig()
            }
        }

        observe(viewModel.screenAwakeLive) { awake ->
            if (awake)
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        observe(viewModel.textSizeLive) { size ->
            if (textAdapter.changeSize(size)) {
                updateTextAdapterConfig()
                postDesired()
            }
        }

        observe(viewModel.textColorLive) { color ->
            if (textAdapter.changeColor(color)) {
                updateTextAdapterConfig()
            }
        }

        observe(viewModel.textFontLive) { font ->
            if (textAdapter.changeFont(font)) {
                updateTextAdapterConfig()
            }
        }

        observe(viewModel.orientationLive) { position ->
            val org = OrientationType.fromSpinner(position)
            requestedOrientation = org.flag
            // el icono y el menú de rotación los pinta Compose (ReaderBottomBar)
        }

        observeNullable(viewModel.ttsLine) { line ->
            updateTTSLine(line)
        }

        // El subrayado del usuario cambió (nuevo, sustituido, quitado, o borrado al terminar de
        // leerlo con el TTS). Se invalida TODO el adapter y no solo lo visible: los holders que
        // están en la caché del RecyclerView se reutilizan sin volver a hacer bind y, si no, al
        // volver a hacer scroll aparecería un subrayado ya borrado. Solo se re-enlaza lo que se
        // ve; el resto queda marcado como sucio hasta que haga falta.
        observeNullable(viewModel.userMark) {
            textAdapter.notifyItemRangeChanged(0, textAdapter.itemCount)
        }

        observe(viewModel.ttsStatus) { status ->
            // el scroll continuo solo avanza mientras la voz está leyendo de verdad
            if (status == TTSHelper.TTSStatus.IsRunning && viewModel.ttsContinuousScroll) {
                startTTSContinuousScroll()
            } else {
                stopTTSContinuousScroll()
            }
            // el cambio de píldora (normal <-> TTS) lo pinta Compose (ReaderBottomBar)
        }

        observe(viewModel.bottomVisibility) { visibility ->
            // barras del sistema + colocación de la píldora (antes showSystemUI/hideSystemUI)
            setSystemUIVisible(visibility)
            if (!visibility) {
                // otherwise we have a shitty bug with tts locking range
                window.decorView.post {
                    updateTTSLine(viewModel.ttsLine.value)
                }
            }
        }

        //here inserted novel chapter text into recyclerview
        observe(viewModel.chapter) { chapter ->
            cachedChapter = chapter.data

            if (chapter.seekToDesired) {
                textAdapter.submitIncomparableList(chapter.data) {
                    viewModel._loadingStatus.postValue(Resource.Success(true))
                    scrollToDesired()
                    onScroll()
                }
            } else {
                textAdapter.submitList(chapter.data) {
                    viewModel._loadingStatus.postValue(Resource.Success(true))
                    onScroll()
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Zona de contenido legacy (llamada desde el AndroidView de Compose)
    // ------------------------------------------------------------------

    /** Infla reader_content.xml y configura el RecyclerView con el mismo código de antes. */
    override fun inflateReaderContent(context: Context): View {
        val content = ReaderContentBinding.inflate(LayoutInflater.from(context))
        contentBinding = content
        setupReaderRecyclerView(content.realText)
        // estilo del overlay inferior con la config del adapter (antes updateOtherTextConfig)
        textAdapter.config.setArgs(
            content.readBattery,
            CONFIG_FONT or CONFIG_COLOR or CONFIG_FONT_BOLD
        )
        textAdapter.config.setArgs(
            content.readTimeClock,
            CONFIG_FONT or CONFIG_COLOR or CONFIG_FONT_BOLD
        )
        content.readOverlay.setBackgroundColor(viewModel.backgroundColor)
        content.readOverlay.isVisible = viewModel.showTime && viewModel.showBattery
        return content.root
    }

    /** Aplica el estado Compose a las vistas legacy del overlay inferior de la zona de texto. */
    override fun updateReaderContentOverlays(
        showTime: Boolean,
        showBattery: Boolean,
        backgroundColor: Int,
        batteryText: String,
    ) {
        val content = contentBinding ?: return
        content.readOverlay.setBackgroundColor(backgroundColor)
        content.readOverlay.isVisible = showTime && showBattery
        content.readTimeClock.isVisible = showTime
        content.readBattery.isVisible = showBattery
        content.readBattery.text = batteryText
    }

    /**
     * La misma configuración que tenía binding.realText en read_main.xml: layout manager,
     * adapter, gestos de overscroll, swipe para el menú de términos y scroll listener con el
     * recorte del área bloqueada del TTS.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupReaderRecyclerView(rv: RecyclerView) {
        rv.apply {
            layoutManager = textLayoutManager
            adapter = textAdapter
            itemAnimator = null
            setOnClickListener {
                viewModel.switchVisibility()
            }
            // testing overscroll
            setOnTouchListener { _, event ->
                // deslizar de derecha a izquierda: abrir el menú de términos sin traducir.
                // Se observa sin consumir el evento: el scroll vertical sigue igual.
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        swipeStartX = event.x
                        swipeStartY = event.y
                        swipeStartTime = event.eventTime
                    }

                    MotionEvent.ACTION_UP -> {
                        currentOverScroll = 0.0f
                        val dx = event.x - swipeStartX
                        val dy = event.y - swipeStartY
                        if (dx <= -swipeMinDistance && dx.absoluteValue > dy.absoluteValue * 2 &&
                            event.eventTime - swipeStartTime <= 1200L &&
                            !untranslatedDrawer.isOpen
                        ) {
                            untranslatedDrawer.open()
                        }
                    }

                    else -> {}
                }

                when (event.action) {
                    MotionEvent.ACTION_MOVE -> {
                        if (event.historySize <= 1) return@setOnTouchListener false
                        val startY = event.getHistoricalY(0, event.historySize - 1)
                        val endY = event.getY(0)
                        val dy = (endY - startY).div(android.content.res.Resources.getSystem().displayMetrics.density)
                            .coerceIn(-1.5f, 1.5f)
                        // if cant scroll in the direction then translate Y with the dy
                        val translated = !canScrollVertically(-1) || !canScrollVertically(1)
                        if (translated) {
                            currentOverScroll += dy * 0.1f
                        }

                        // if we can scroll down then we cant translate down
                        if (canScrollVertically(1) && currentOverScroll < 0.0f) {
                            currentOverScroll = 0.0f
                            return@setOnTouchListener false
                        }

                        // if we can scroll up then we cant translate up
                        if (canScrollVertically(-1) && currentOverScroll > 0.0f) {
                            currentOverScroll = 0.0f
                            return@setOnTouchListener false
                        }

                        return@setOnTouchListener false
                    }

                    else -> {}
                }
                return@setOnTouchListener false
            }

            addOnScrollListener(object :
                RecyclerView.OnScrollListener() {
                var updateFromCode = false
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy != 0 && !updateFromCode) {
                        if (ttsProgrammaticScroll) {
                            // scroll hecho por el propio TTS (modo continuo): pasa sin
                            // recortarse contra el área bloqueada, ya se desplaza con la vista
                            currentScroll += dy
                            ttsProgrammaticLastDy = dy
                        } else {
                            var rdy = dy

                            lockTop?.let { lock ->
                                if (currentScroll + rdy > lock) {
                                    rdy = lock - currentScroll
                                    fling(0, 0)
                                }
                            }

                            lockBottom?.let { lock ->
                                if (currentScroll + rdy < lock) {
                                    rdy = lock - currentScroll
                                    fling(0, 0)
                                }
                            }

                            if (currentOverScroll < 0.0f && rdy < 0) {
                                rdy = 0
                            } else if (currentOverScroll > 0.0f && rdy > 0) {
                                rdy = 0
                            }

                            currentScroll += dy
                            val delta = rdy - dy
                            if (delta != 0 && canScrollVertically(delta)) {
                                //updateFromCode = true
                                scrollBy(0, delta)
                            }
                        }
                    } else {
                        updateFromCode = false
                        onScroll()
                    }

                    super.onScrolled(recyclerView, dx, dy)
                }

                //this is to reduce onScroll calls
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    super.onScrollStateChanged(recyclerView, newState)
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        // el usuario toma el control: se cancela la animación de acompañamiento
                        cancelTtsScrollAnimation()
                    }
                    if (newState == RecyclerView.SCROLL_STATE_SETTLING || newState == RecyclerView.SCROLL_STATE_IDLE) {
                        onScroll()
                    }
                }
            })
        }
    }

    // ------------------------------------------------------------------
    // Host del drawer legacy + barras del sistema
    // ------------------------------------------------------------------

    /**
     * Mueve las capas del menú de términos (drawer, píldora de búsqueda y Sustituir a pantalla
     * completa) a un host transparente colocado por encima de la UI Compose, dentro de
     * android.R.id.content. Se conservan sus LayoutParams (gravedad/márgenes).
     */
    private fun setupDrawerOverlayHost() {
        drawerOverlayHost = FrameLayout(this)
        listOf(
            binding.untranslatedDrawerRoot,
            binding.untranslatedSearchPill,
            binding.untranslatedReplaceFull,
        ).forEach { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            drawerOverlayHost.addView(view, view.layoutParams)
        }
        window.decorView.findViewById<ViewGroup>(android.R.id.content)?.addView(
            drawerOverlayHost,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    /**
     * Barras del sistema del lector. Sustituye a showSystemUI/hideSystemUI: ya no alterna
     * setDecorFitsSystemWindows (siempre edge-to-edge, el padding lo pone Compose) ni anima
     * las vistas del XML (las barras Compose entran/salen con AnimatedVisibility).
     */
    override fun setSystemUIVisible(visible: Boolean) {
        if (visible) {
            WindowInsetsControllerCompat(window, window.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
        } else {
            WindowInsetsControllerCompat(window, window.decorView).let { controller ->
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        // la píldora de búsqueda se coloca justo encima del menú desplegado (o cerca del borde)
        updateSearchPillPosition(visible)
    }

    /**
     * Mantiene la píldora de la búsqueda del panel en una zona sin texto: justo encima del
     * menú inferior cuando está desplegado (así se ve también con los menús abiertos) o
     * cerca del borde si el lector está limpio. Nunca tapa la coincidencia, que siempre se
     * coloca al inicio de la pantalla.
     */
    private fun updateSearchPillPosition(bottomMenuVisible: Boolean) {
        val pill = binding.untranslatedSearchPill
        val layoutParams = pill.layoutParams as FrameLayout.LayoutParams
        layoutParams.bottomMargin =
            if (bottomMenuVisible) bottomBarHeightPx + 8.toPx else 16.toPx
        pill.layoutParams = layoutParams
    }

    override fun onBottomBarHeightChanged(px: Int) {
        if (bottomBarHeightPx == px) return
        bottomBarHeightPx = px
        updateSearchPillPosition(viewModel.bottomVisibility.value == true)
    }

    // ------------------------------------------------------------------
    // Diálogos legacy que Compose abre (funcionan sobre la ventana normal)
    // ------------------------------------------------------------------

    /** Diálogo de capítulos (el antiguo listener de read_action_chapters). */
    override fun openChapterDialog() {
        val titles = viewModel.chaptersTitles.value ?: return
        val builderSingle: AlertDialog.Builder = AlertDialog.Builder(this)
        val currentChapter = viewModel.desiredIndex?.index
        // cant be too safe here
        val validChapter =
            currentChapter != null && currentChapter >= 0 && currentChapter < titles.size
        if (validChapter) {
            builderSingle.setTitle(titles[currentChapter].asString(this)) //  "Select Chapter"
        } else {
            builderSingle.setTitle(R.string.select_chapter)
        }

        val dialogBinding = ChapterSelectDialogSearchBinding.inflate(layoutInflater)
        // altura fija para que el dialogo no cambie de tamano al filtrar
        dialogBinding.chapterSearchRoot.layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.6f).toInt()
            )

        val allTitles = titles.map { it.asString(this) }
        // posiciones (indice real del capitulo) que se muestran ahora mismo en la lista
        var shownIndices: List<Int> = allTitles.indices.toList()

        val arrayAdapter = ArrayAdapter<String>(this, R.layout.chapter_select_dialog)
        arrayAdapter.addAll(allTitles)
        dialogBinding.chapterSearchList.adapter = arrayAdapter

        builderSingle.setView(dialogBinding.root)
        builderSingle.setNegativeButton(R.string.cancel) { dialog, _ -> dialog.dismiss() }

        val dialog = builderSingle.create()

        fun markCurrentChapter() {
            val list = dialogBinding.chapterSearchList
            list.clearChoices()
            val pos = if (validChapter) shownIndices.indexOf(currentChapter) else -1
            if (pos >= 0) {
                list.setItemChecked(pos, true)
            }
            arrayAdapter.notifyDataSetChanged()
        }

        dialogBinding.chapterSearchList.setOnItemClickListener { _, _, position, _ ->
            val realIndex = shownIndices.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            viewModel.seekToChapter(realIndex)
        }

        dialogBinding.chapterSearchBar.setOnQueryTextListener(object :
            SearchView.OnQueryTextListener {
            private fun filter(query: String?) {
                val q = query?.trim().orEmpty()
                shownIndices = if (q.isEmpty()) {
                    allTitles.indices.toList()
                } else {
                    allTitles.indices.filter { allTitles[it].contains(q, ignoreCase = true) }
                }
                arrayAdapter.clear()
                arrayAdapter.addAll(shownIndices.map { allTitles[it] })
                markCurrentChapter()
            }

            override fun onQueryTextSubmit(query: String?): Boolean {
                filter(query)
                dialogBinding.chapterSearchBar.clearFocus()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                filter(newText)
                return true
            }
        })

        // que el buscador siga visible al abrir el teclado, sin abrirlo automaticamente
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        )
        dialog.show()
        dialogBinding.chapterSearchBar.clearFocus()

        markCurrentChapter()
        if (validChapter) {
            dialogBinding.chapterSearchList.setSelection(currentChapter)
        }
    }

    /** Diálogo de fuentes (el antiguo listener de read_show_fonts). */
    override fun showFontsDialog() {
        showFonts()
    }

    /** Diálogo de color personalizado (el antiguo círculo "+" de read_settings_colors). */
    override fun openCustomColorDialog() {
        val builder: AlertDialog.Builder = AlertDialog.Builder(this)
        builder.setTitle(getString(R.string.reading_color))

        val colorAdapter =
            ArrayAdapter<String>(this, R.layout.chapter_select_dialog)
        val array = arrayListOf(
            getString(R.string.background_color),
            getString(R.string.text_color)
        )
        colorAdapter.addAll(array)

        builder.setPositiveButton(R.string.ok) { dialog, _ ->
            dialog.dismiss()
        }

        builder.setAdapter(colorAdapter) { _, which ->
            ColorPickerDialog.newBuilder()
                .setDialogId(which)
                .setColor(
                    when (which) {
                        0 -> viewModel.backgroundColor
                        1 -> viewModel.textColor
                        else -> 0
                    }
                )
                .show(readActivity ?: return@setAdapter)
        }

        builder.show()
    }

    /** Idioma del TTS (el antiguo listener de read_language). */
    override fun openTtsLocaleDialog() {
        ioSafe {
            val tts = viewModel.ttsSession?.requireTTS() ?: return@ioSafe

            runOnUiThread {
                val languages = mutableListOf<Locale?>(null).apply {
                    addAll(tts.availableLanguages?.filterNotNull() ?: emptySet())
                }
                showDialog(
                    languages.map {
                        it?.displayName ?: getString(R.string.default_text)
                    },
                    languages.indexOf(tts.voice?.locale),
                    getString(R.string.tts_locale), false, {}
                ) { index ->
                    viewModel.setTTSLanguage(languages.getOrNull(index))
                }
            }
        }
    }

    /** Voz del TTS (el antiguo listener de read_voice). */
    override fun openTtsVoiceDialog() {
        ioSafe {
            val tts = viewModel.ttsSession?.requireTTS() ?: return@ioSafe

            runOnUiThread {
                val matchAgainst = tts.voice.locale
                val voices =
                    mutableListOf<Pair<String, Voice?>>(getString(R.string.default_text) to null).apply {
                        val voicesFiltered =
                            tts.voices.filter { it != null && it.locale == matchAgainst }
                                .map {
                                    ("${it.name} ${
                                        if (it.isNetworkConnectionRequired) {
                                            "(☁)"
                                        } else {
                                            ""
                                        }
                                    }") to it
                                }

                        addAll(voicesFiltered.sortedBy { (name, _) -> name })
                    }

                showDialog(
                    voices.map { it.first },
                    voices.map { it.second }.indexOf(tts.voice),
                    getString(R.string.tts_locale), false, {}
                ) { index ->
                    val voice = voices.getOrNull(index)?.second
                    viewModel.setTTSVoice(voice)
                }
            }
        }
    }

    /** Temporizador de apagado del TTS (el antiguo listener de read_sleep_timer). */
    override fun openSleepTimerDialog() {
        val items =
            mutableListOf(
                getString(R.string.default_text) to 0L,
            )

        for (i in 1L..120L) {
            items.add(
                getString(R.string.sleep_format).format(i.toInt()) to (i * 60000L)
            )
        }

        showDialog(
            items.map {
                it.first
            },
            items.map { it.second }.indexOf(viewModel.ttsTimer),
            getString(R.string.sleep_timer), false, {}
        ) { index ->
            viewModel.ttsTimer = items[index].second
        }
    }

    /** Checkbox de scroll continuo del TTS (la lógica del setOnCheckedChangeListener). */
    override fun setContinuousScroll(enabled: Boolean) {
        if (enabled && viewModel.isTTSRunning()) {
            startTTSContinuousScroll()
        } else if (!enabled) {
            stopTTSContinuousScroll()
        }
    }

    /** Botón "Aplicar" de traducción (la lógica de read_apply_translation). */
    override fun onApplyTranslation(onSheetClosed: () -> Unit) {
        ioSafe {
            try {
                if (!viewModel.requireMLDownload()) {
                    viewModel.applyMLSettings(true)
                    runOnUiThread { onSheetClosed() }

                    return@ioSafe
                }
                runOnUiThread {
                    val builder: AlertDialog.Builder =
                        AlertDialog.Builder(this@ReadActivity2, R.style.AlertDialogCustom)
                    builder.setTitle(R.string.download_ml)
                    builder.setMessage(R.string.download_ml_long)
                    builder.setPositiveButton(R.string.download) { _, _ ->
                        viewModel.applyMLSettings(true)
                        onSheetClosed()
                    }
                    builder.setCancelable(true)
                    builder.setNegativeButton(R.string.cancel) { _, _ -> }
                    builder.show()
                }
            } catch (t: Throwable) {
                showToast(t.message ?: t.toString())
            }
        }
    }

    /** Long-press en "Aplicar": fuerza una traducción AI/DeepL fresca del capítulo. */
    override fun onRetranslateChapter(onSheetClosed: () -> Unit) {
        if (!viewModel.mlUseAiTranslation && !viewModel.mlUseDeepLTranslation) return
        showToast(R.string.retranslating_chapter)
        viewModel.reTranslateChapter(viewModel.currentIndex)
        onSheetClosed()
    }

    /**
     * Pestaña legacy "Sustituir" para el panel Compose: se infla read_bottom_settings.xml
     * detached, se despega su bloque de sustituciones y se monta ReadReplaceTab sobre él.
     */
    override fun createReplaceTabView(novelName: String, onChanged: () -> Unit): View {
        val settingsBinding = ReadBottomSettingsBinding.inflate(layoutInflater)
        val container = settingsBinding.tabReplaceContainer
        (container.parent as? ViewGroup)?.removeView(container)
        container.isVisible = true
        ReadReplaceTab(this, settingsBinding, novelName, onChanged).setup()
        return container
    }
}

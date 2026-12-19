package com.lagradost.quicknovel.ui

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.R
import java.util.concurrent.ConcurrentHashMap

const val LIBRARY_LOCKED_LISTS_KEY = "library_locked_lists_data"

/** Segundos que una categoría desbloqueada sigue abierta tras salir de la biblioteca (0 = al salir). */
const val LIBRARY_LOCK_TIMEOUT_KEY = "library_lock_timeout_seconds"

/**
 * Categorías de la biblioteca protegidas con huella (o con el bloqueo de pantalla
 * del dispositivo). [ids] guarda los id de [LibraryList] que el usuario marcó como
 * privados en Ajustes > Listas de la biblioteca.
 */
data class LibraryLockedLists(val ids: List<Int> = emptyList())

/** Estado del método de verificación del dispositivo. */
enum class AuthState {
    /** Hay huella o bloqueo de pantalla utilizable. */
    AVAILABLE,

    /** No hay ni huella ni bloqueo de pantalla: la verificación es imposible de forma permanente. */
    NOT_SET_UP,

    /** Existe pero ahora mismo no responde (sensor ocupado, actualización pendiente...). */
    TEMPORARILY_UNAVAILABLE,
}

/**
 * Bloqueo con huella de categorías de la biblioteca (como la pantalla de bloqueo del móvil).
 *
 * Dos capas de estado:
 * - Persistente: las categorías PROTEGIDAS ([LibraryLockedLists]). Sobrevive al reinicio y
 *   se guarda en memoria tras la primera lectura: la censura se consulta en cada tarjeta
 *   que se pinta, y antes cada consulta deserializaba el JSON de nuevo.
 * - De sesión: las categorías DESBLOQUEADAS. Nunca se guarda (un reinicio de la app
 *   bloquea todo). Se vuelven a bloquear al salir de la biblioteca, ya sea al instante o
 *   pasado el tiempo configurado en [getTimeoutSeconds].
 *
 * Una novela está CENSURADA (portada pixelada y nombre oculto) mientras pertenezca a
 * alguna categoría protegida que siga bloqueada en la sesión. Se censura en TODAS las
 * pestañas (Biblioteca, Descargas e Historial), no sólo en la de la categoría, para que
 * el nombre no se filtre por otra lista.
 */
object LibraryLockManager {

    /** Huella O bloqueo de pantalla: si el dispositivo tiene PIN/patrón pero no huella
     * registrada, el propio prompt del sistema ofrece abrir con el bloqueo de pantalla. */
    private val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    // ===== Categorías protegidas (persistente + caché) =====

    @Volatile
    private var lockedCache: Set<Int>? = null

    fun getLockedIds(): Set<Int> =
        lockedCache ?: (getKey<LibraryLockedLists>(LIBRARY_LOCKED_LISTS_KEY)?.ids?.toSet()
            ?: emptySet()).also { lockedCache = it }

    /** Descarta la caché: la próxima consulta vuelve a leer el almacenamiento (restaurar una
     * copia de seguridad o cualquier escritura externa de la clave). */
    fun reloadFromStorage() {
        lockedCache = null
    }

    private fun saveLockedIds(ids: Set<Int>) {
        lockedCache = ids
        setKey(LIBRARY_LOCKED_LISTS_KEY, LibraryLockedLists(ids.toList().sorted()))
    }

    fun isLocked(id: Int): Boolean = id in getLockedIds()

    /** Hay alguna categoría protegida. Camino rápido de la censura: sin categorías
     * protegidas no hace falta consultar a qué listas pertenece cada novela. */
    fun hasLockedLists(): Boolean = getLockedIds().isNotEmpty()

    /** Hay alguna categoría protegida que siga bloqueada en esta sesión. */
    fun hasHiddenCategories(): Boolean = getLockedIds().any { it !in unlockedNow }

    /** Marca la categoría como protegida (no pide huella: proteger no da acceso a nada). */
    fun lockList(id: Int) {
        saveLockedIds(getLockedIds() + id)
    }

    /** Quita la protección de la categoría (acción de baja seguridad, no revela contenido). */
    fun unlockList(id: Int) {
        saveLockedIds(getLockedIds() - id)
        unlockedNow.remove(id)
    }

    /** La lista se ha borrado: olvida su protección para que un id reutilizado por una lista
     * nueva no herede un candado que no puso el usuario. */
    fun forget(id: Int) {
        if (id in getLockedIds()) unlockList(id) else unlockedNow.remove(id)
    }

    // ===== Desbloqueo de sesión (volátil) =====

    private val unlockedNow: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    fun isUnlocked(id: Int): Boolean = id in unlockedNow

    /** La categoría protegida sigue bloqueada en esta sesión. */
    fun isCategoryHidden(id: Int): Boolean = isLocked(id) && !isUnlocked(id)

    /** Primer id de categoría protegida que siga bloqueada entre las que pertenecen a la novela. */
    fun firstLockedCategoryFor(listIds: Set<Int>): Int? {
        val locked = getLockedIds()
        if (locked.isEmpty()) return null
        return listIds.firstOrNull { it in locked && it !in unlockedNow }
    }

    /** La novela se censura si pertenece a alguna categoría protegida aún bloqueada. */
    fun isNovelHidden(listIds: Set<Int>): Boolean = firstLockedCategoryFor(listIds) != null

    /** Vuelve a bloquear todas las categorías desbloqueadas.
     * @return true si había alguna desbloqueada (y por tanto hay que repintar). */
    fun relockAll(): Boolean {
        val hadUnlocked = unlockedNow.isNotEmpty()
        unlockedNow.clear()
        return hadUnlocked
    }

    private fun markUnlocked(listId: Int) {
        unlockedNow.add(listId)
    }

    // ===== Bloqueo automático =====

    fun getTimeoutSeconds(): Int = (getKey<Int>(LIBRARY_LOCK_TIMEOUT_KEY) ?: 0).coerceAtLeast(0)

    fun setTimeoutSeconds(seconds: Int) {
        setKey(LIBRARY_LOCK_TIMEOUT_KEY, seconds.coerceAtLeast(0))
    }

    /** Instante (elapsedRealtime) en que se salió de la biblioteca; 0 = no pendiente. */
    @Volatile
    private var leftAtMs = 0L

    /**
     * La pantalla de la biblioteca (Biblioteca/Descargas o Historial) deja de estar visible.
     *
     * - Una rotación de pantalla también pasa por onPause pero NO es salir: antes volvía a
     *   pedir la huella al girar el móvil ([isChangingConfigurations]).
     * - Con tiempo 0 se bloquea al instante, como la pantalla de bloqueo del móvil.
     * - Con tiempo > 0 sólo se anota cuándo se salió; [onLibraryEntered] decide al volver.
     *
     * @return true si cambió el estado de censura y hay que repintar las tarjetas.
     */
    fun onLibraryLeft(isChangingConfigurations: Boolean): Boolean {
        if (isChangingConfigurations) return false
        if (!hasLockedLists()) return false
        if (getTimeoutSeconds() == 0) {
            val hadUnlocked = unlockedNow.isNotEmpty()
            relockAll()
            leftAtMs = 0L
            return hadUnlocked
        }
        // Se conserva la primera salida: pasar de la biblioteca al historial y al revés no
        // debe renovar el plazo.
        if (leftAtMs == 0L) leftAtMs = SystemClock.elapsedRealtime()
        return false
    }

    /** Se vuelve a la biblioteca: si pasó el plazo de bloqueo automático se vuelve a bloquear todo.
     * @return true si cambió el estado de censura. */
    fun onLibraryEntered(): Boolean {
        val left = leftAtMs
        leftAtMs = 0L
        if (left == 0L || unlockedNow.isEmpty()) return false
        val away = SystemClock.elapsedRealtime() - left
        if (away < getTimeoutSeconds() * 1000L) return false
        relockAll()
        return true
    }

    // ===== Autenticación biométrica =====

    /** Una sola verificación a la vez (cambiar de pestaña dispara varias a la vez). La sesión
     * se libera sola si la actividad se destruye con el prompt abierto: antes el candado de
     * "ya hay un prompt" quedaba puesto para siempre y no se podía volver a desbloquear. */
    private class AuthSession(val activity: FragmentActivity) : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = endSession(this)
    }

    private var session: AuthSession? = null

    @Synchronized
    private fun beginSession(activity: FragmentActivity): AuthSession? {
        if (session != null) return null
        return AuthSession(activity).also {
            session = it
            activity.lifecycle.addObserver(it)
        }
    }

    @Synchronized
    private fun endSession(s: AuthSession) {
        if (session === s) session = null
        s.activity.lifecycle.removeObserver(s)
    }

    fun authState(context: Context?): AuthState {
        if (context == null) return AuthState.TEMPORARILY_UNAVAILABLE
        return when (BiometricManager.from(context).canAuthenticate(AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> AuthState.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> AuthState.NOT_SET_UP
            else -> AuthState.TEMPORARILY_UNAVAILABLE
        }
    }

    /** true si el dispositivo tiene huella o bloqueo de pantalla usable. */
    fun canAuthenticate(context: Context?): Boolean = authState(context) == AuthState.AVAILABLE

    /**
     * Pide huella (o bloqueo de pantalla) para DESBLOQUEAR la categoría en esta sesión.
     * Al tener éxito marca la categoría como desbloqueada y llama a [onUnlocked].
     *
     * Si el dispositivo ya no tiene ningún método de bloqueo (se borró la huella y el
     * PIN), el prompt es imposible: en lugar de dejar la categoría bloqueada para
     * siempre se ofrece quitarle la protección explícitamente. Si el método existe pero
     * falla ahora mismo, sólo se avisa: no es motivo para ofrecer quitar la protección.
     *
     * @return true si se abrió el prompt (o el diálogo alternativo).
     */
    fun requestUnlock(
        activity: Activity?,
        listId: Int?,
        listName: CharSequence?,
        onUnlocked: () -> Unit,
    ): Boolean {
        if (listId == null) return false
        val fa = activity as? FragmentActivity ?: return false
        when (authState(fa)) {
            AuthState.NOT_SET_UP -> {
                showNoAuthDialog(fa, listId, listName, onUnlocked)
                return true
            }

            AuthState.TEMPORARILY_UNAVAILABLE -> {
                showToast(R.string.library_lock_unavailable)
                return false
            }

            AuthState.AVAILABLE -> Unit
        }
        return authenticate(fa, listName) {
            markUnlocked(listId)
            onUnlocked()
        }
    }

    /**
     * Pide huella para QUITAR la protección de una categoría (Ajustes). Si no hay
     * método de bloqueo en el dispositivo se permite directamente: quitar
     * protección es degradar seguridad, no acceder a contenido.
     */
    fun requestUnprotect(activity: Activity?, listId: Int, onDone: () -> Unit) {
        requireAuthFor(activity, listId, null) {
            unlockList(listId)
            onDone()
        }
    }

    /**
     * Ejecuta [onAllowed] si la acción sobre la categoría [listId] está permitida: siempre
     * si no está protegida; si lo está, tras verificar al usuario. Sirve para las acciones
     * que desvelarían su contenido sin pasar por el desbloqueo (borrar la lista, quitar la
     * protección). Sin método de bloqueo en el dispositivo se permite, igual que quitar
     * la protección.
     */
    fun requireAuthFor(
        activity: Activity?,
        listId: Int,
        listName: CharSequence?,
        onAllowed: () -> Unit,
    ) {
        if (!isLocked(listId)) {
            onAllowed()
            return
        }
        val fa = activity as? FragmentActivity
        when (authState(fa)) {
            AuthState.NOT_SET_UP -> onAllowed()
            AuthState.TEMPORARILY_UNAVAILABLE -> showToast(R.string.library_lock_unavailable)
            AuthState.AVAILABLE ->
                authenticate(fa!!, listName ?: fa.getString(R.string.library_list_lock), onAllowed)
        }
    }

    private fun authenticate(
        activity: FragmentActivity,
        subtitle: CharSequence?,
        onAuthenticated: () -> Unit,
    ): Boolean {
        val s = beginSession(activity) ?: return false
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    endSession(s)
                    onAuthenticated()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    endSession(s)
                    // El usuario que cancela ya vio el prompt; sólo avisamos de fallos reales.
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        showToast(errString.toString(), Toast.LENGTH_LONG)
                    }
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(R.string.library_lock_prompt_title))
            .apply {
                if (!subtitle.isNullOrBlank()) {
                    setSubtitle(
                        activity.getString(R.string.library_lock_prompt_subtitle, subtitle)
                    )
                }
            }
            // Con DEVICE_CREDENTIAL no se pone texto negativo: el sistema muestra
            // él mismo el botón de cancelar / "usar bloqueo de pantalla".
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()

        return try {
            prompt.authenticate(info)
            true
        } catch (t: Throwable) {
            endSession(s)
            showToast(R.string.library_lock_unavailable)
            false
        }
    }

    private fun showNoAuthDialog(
        activity: FragmentActivity,
        listId: Int,
        listName: CharSequence?,
        onUnlocked: () -> Unit,
    ) {
        AlertDialog.Builder(activity, R.style.AlertDialogCustom)
            .setTitle(R.string.library_lock_no_auth_title)
            .setMessage(R.string.library_lock_no_auth_message)
            .setPositiveButton(R.string.library_lock_no_auth_remove) { _, _ ->
                unlockList(listId)
                showToast(
                    activity.getString(
                        R.string.library_lock_no_auth_removed,
                        listName ?: ""
                    ),
                    Toast.LENGTH_LONG
                )
                onUnlocked()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

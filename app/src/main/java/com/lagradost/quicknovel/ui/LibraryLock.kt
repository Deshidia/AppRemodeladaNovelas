package com.lagradost.quicknovel.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.R
import java.util.concurrent.atomic.AtomicBoolean

const val LIBRARY_LOCKED_LISTS_KEY = "library_locked_lists_data"

/**
 * Categorías de la biblioteca protegidas con huella (o con el bloqueo de pantalla
 * del dispositivo). [ids] guarda los id de [LibraryList] que el usuario marcó como
 * privados en Ajustes > Listas de la biblioteca.
 */
data class LibraryLockedLists(val ids: List<Int> = emptyList())

/**
 * Bloqueo con huella de categorías de la biblioteca (como la pantalla de bloqueo del móvil).
 *
 * Dos capas de estado:
 * - Persistente: las categorías PROTEGIDAS ([LibraryLockedLists]). Sobrevive al reinicio.
 * - De sesión: las categorías DESBLOQUEADAS en esta sesión de la biblioteca. Nunca se
 *   guarda; al salir de la pantalla de la biblioteca se vuelve a bloquear todo
 *   ([relockAll]), igual que un móvil se bloquea al apagar la pantalla.
 *
 * Una novela está CENSURADA (portada pixelada y nombre oculto) mientras pertenezca a
 * alguna categoría protegida que siga bloqueada en la sesión. Se censura en TODAS las
 * pestañas, no sólo en la de la categoría, para que el nombre no se filtre por otra lista.
 */
object LibraryLockManager {

    /** Huella O bloqueo de pantalla: si el dispositivo tiene PIN/patrón pero no huella
     * registrada, el propio prompt del sistema ofrece abrir con el bloqueo de pantalla. */
    private val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** Evita dos prompts a la vez (cambiar de pestaña dispara varios a la vez). */
    private val authenticating = AtomicBoolean(false)

    // ===== Categorías protegidas (persistente) =====

    fun getLockedIds(): Set<Int> =
        getKey<LibraryLockedLists>(LIBRARY_LOCKED_LISTS_KEY)?.ids?.toSet() ?: emptySet()

    private fun saveLockedIds(ids: Set<Int>) {
        setKey(LIBRARY_LOCKED_LISTS_KEY, LibraryLockedLists(ids.toList().sorted()))
    }

    fun isLocked(id: Int): Boolean = id in getLockedIds()

    /** Marca la categoría como protegida (no pide huella: proteger no da acceso a nada). */
    fun lockList(id: Int) {
        saveLockedIds(getLockedIds() + id)
    }

    /** Quita la protección de la categoría (acción de baja seguridad, no revela contenido). */
    fun unlockList(id: Int) {
        saveLockedIds(getLockedIds() - id)
        unlockedNow.remove(id)
    }

    // ===== Desbloqueo de sesión (volátil) =====

    private val unlockedNow = mutableSetOf<Int>()

    fun isUnlocked(id: Int): Boolean = id in unlockedNow

    /** La categoría protegida sigue bloqueada en esta sesión. */
    fun isCategoryHidden(id: Int): Boolean = isLocked(id) && !isUnlocked(id)

    /** Primer id de categoría protegida que siga bloqueada entre las que pertenecen a la novela. */
    fun firstLockedCategoryFor(listIds: Set<Int>): Int? =
        listIds.firstOrNull { isCategoryHidden(it) }

    /** La novela se censura si pertenece a alguna categoría protegida aún bloqueada. */
    fun isNovelHidden(listIds: Set<Int>): Boolean = firstLockedCategoryFor(listIds) != null

    /** Vuelve a bloquear todas las categorías desbloqueadas (al salir de la biblioteca). */
    fun relockAll() {
        synchronized(unlockedNow) {
            unlockedNow.clear()
        }
    }

    // ===== Autenticación biométrica =====

    /** true si el dispositivo tiene huella o bloqueo de pantalla usable. */
    fun canAuthenticate(context: Context?): Boolean {
        if (context == null) return false
        return BiometricManager.from(context)
            .canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Pide huella (o bloqueo de pantalla) para DESBLOQUEAR la categoría en esta sesión.
     * Al tener éxito marca la categoría como desbloqueada y llama a [onUnlocked].
     *
     * Si el dispositivo ya no tiene ningún método de bloqueo (se borró la huella y el
     * PIN), el prompt es imposible: en lugar de dejar la categoría bloqueada para
     * siempre se ofrece quitarle la protección explícitamente.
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
        if (!authenticating.compareAndSet(false, true)) return false

        if (!canAuthenticate(fa)) {
            // Punto sin salida: sin huella ni bloqueo de pantalla no hay forma de
            // verificarse; dejaría la categoría inaccesible para siempre.
            authenticating.set(false)
            showNoAuthDialog(fa, listId, listName, onUnlocked)
            return true
        }

        return showPrompt(
            fa,
            listName,
            onAuthenticated = {
                markUnlocked(listId)
                onUnlocked()
            },
            onDone = { authenticating.set(false) }
        )
    }

    /**
     * Pide huella para QUITAR la protección de una categoría (Ajustes). Si no hay
     * método de bloqueo en el dispositivo se permite directamente: quitar
     * protección es degradar seguridad, no acceder a contenido.
     */
    fun requestUnprotect(activity: Activity?, listId: Int, onDone: () -> Unit) {
        val fa = activity as? FragmentActivity
        if (fa == null || !canAuthenticate(fa)) {
            unlockList(listId)
            onDone()
            return
        }
        if (!authenticating.compareAndSet(false, true)) return
        showPrompt(
            fa,
            fa.getString(R.string.library_list_lock),
            onAuthenticated = {
                unlockList(listId)
                onDone()
            },
            onDone = { authenticating.set(false) }
        )
    }

    private fun markUnlocked(listId: Int) {
        synchronized(unlockedNow) {
            unlockedNow.add(listId)
        }
    }

    private fun showPrompt(
        activity: FragmentActivity,
        subtitle: CharSequence?,
        onAuthenticated: () -> Unit,
        onDone: () -> Unit,
    ): Boolean {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onDone()
                    onAuthenticated()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onDone()
                    // El usuario que cancela ya vio el prompt; sólo avisamos de fallos reales.
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED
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
            onDone()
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

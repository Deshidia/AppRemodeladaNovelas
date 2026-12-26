package com.lagradost.quicknovel

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * La actividad que está en pantalla ahora mismo, sea la principal o el lector.
 *
 * [CommonActivity.activity] solo la fija `MainActivity`: mientras se lee, esa actividad está
 * detenida (su ventana no se ve), un WebView montado en ella no recibe fotogramas —Turnstile
 * no avanza— y encima no se le puede enseñar un diálogo. Este registro sigue el ciclo de vida
 * de TODAS las actividades (lo instala `BaseApplication.onCreate`) y responde dos preguntas:
 * si hay alguien delante al que preguntar ([hasScreen]) y en qué ventana hay que trabajar
 * ([host]). Solo se toca desde el hilo principal.
 */
object Foreground : Application.ActivityLifecycleCallbacks {
    /** La actividad resumed; null durante el relevo entre dos pantallas o en segundo plano. */
    @Volatile
    private var resumed: WeakReference<Activity>? = null

    /** La última que arrancó y sigue viva: ventana durante el relevo y respaldo como contexto. */
    @Volatile
    private var latest: WeakReference<Activity>? = null

    /** Actividad resumed y viva: la única a la que se puede enseñar un diálogo. */
    fun resumedActivity(): Activity? = resumed?.get()?.alive()

    /**
     * Ventana en la que montar un WebView oculto: la actividad resumed; en el relevo (la nueva
     * ya arrancó pero aún no se ve), la que va a entrar. Null solo si la app no tiene ninguna
     * actividad con vida (trabajo en segundo plano tras cerrarse).
     */
    fun host(): Activity? = resumedActivity() ?: latest?.get()?.alive()

    /** ¿Hay alguna actividad con vida, aunque esté en segundo plano? */
    fun hasScreen(): Boolean = latest?.get()?.alive() != null

    private fun Activity.alive() = takeIf { !isFinishing && !isDestroyed }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityStarted(activity: Activity) {
        latest = WeakReference(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
        if (latest?.get() === activity) latest = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

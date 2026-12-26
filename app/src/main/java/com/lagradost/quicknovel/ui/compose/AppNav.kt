package com.lagradost.quicknovel.ui.compose

import android.net.Uri
import androidx.navigation.NavHostController

/**
 * Puente de navegación para todo lo que no es un composable (providers, downloaders, helpers...).
 *
 * Equivale a lo que antes hacía `MainActivity.navigate`/`loadResult` contra el
 * NavHostFragment XML; ahora el NavHost vive en Compose (QuickNovelApp) y se guarda aquí.
 */
object AppNav {

    // ---- Rutas de las pestañas principales (barra inferior) ----
    const val ROUTE_BIBLIOTECA = "biblioteca"
    const val ROUTE_BUSQUEDA = "busqueda"
    const val ROUTE_HISTORIAL = "historial"
    const val ROUTE_AJUSTES = "ajustes"
    const val ROUTE_INICIO = "inicio"

    // ---- Rutas con argumentos ----
    // resultado/{url}/{apiName}/{startAction}      (antigua action global_to_navigation_results)
    // explorar/{url}/{mainCategory}/{orderBy}/{tag} (antigua action global_to_navigation_mainpage)
    const val ROUTE_RESULTADO = "resultado/{url}/{apiName}/{startAction}"
    const val ROUTE_EXPLORAR = "explorar/{url}/{mainCategory}/{orderBy}/{tag}"

    const val ARG_URL = "url"
    const val ARG_API_NAME = "apiName"
    const val ARG_START_ACTION = "startAction"
    const val ARG_MAIN_CATEGORY = "mainCategory"
    const val ARG_ORDER_BY = "orderBy"
    const val ARG_TAG = "tag"

    fun routeResultado(url: String, apiName: String, startAction: Int = 0): String =
        "resultado/${Uri.encode(url)}/${Uri.encode(apiName)}/$startAction"

    fun routeExplorar(url: String, mainCategory: Int = 0, orderBy: Int = 0, tag: Int = 0): String =
        "explorar/${Uri.encode(url)}/$mainCategory/$orderBy/$tag"

    /** Referencia al controlador; la fija QuickNovelApp al crear el NavHost. */
    var controller: NavHostController? = null

    /**
     * Navega a una pestaña principal con la misma semántica que tenía el BottomNavigationView:
     * sube hasta la raíz, no apila duplicados y conserva el estado de la pestaña.
     */
    fun navigateTab(route: String) {
        val c = controller ?: return
        c.navigate(route) {
            popUpTo(c.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Navega apilando una pantalla encima (ficha de novela, explorar un proveedor...). */
    fun navigate(route: String) {
        controller?.navigate(route)
    }

    /**
     * Navega a la biblioteca con argumentos con la semántica EXACTA del navOptions original
     * (MainActivity.navOptions: launchSingleTop + popUpTo(navigation_download, inclusive=false)):
     * se recorta todo lo que esté encima de la raíz SIN guardar su estado (las fichas que el
     * fragmento original destruía) y la entrada raíz se reutiliza con los nuevos argumentos.
     *
     * Así, la biblioteca filtrada por proveedor ("Proveedor: X") NO deja una segunda
     * biblioteca apilada ni fichas fantasma debajo: la pila queda igual que con el grafo XML
     * y "atrás" tras salir de un capítulo siempre devuelve al mismo sitio que antes de Compose.
     */
    fun navigateTabReset(route: String) {
        val c = controller ?: return
        c.navigate(route) {
            popUpTo(c.graph.startDestinationId) { saveState = false }
            launchSingleTop = true
        }
    }

    /**
     * Equivale a la antigua [com.lagradost.quicknovel.MainActivity.navOptions] usada por código externo.
     */
    fun navigateMain(route: String) = navigateTab(route)

    /** Vuelve atrás si hay algo en la pila; devuelve si consumió el evento. */
    fun goBack(): Boolean {
        val c = controller ?: return false
        return if (c.previousBackStackEntry != null) {
            c.popBackStack()
            true
        } else {
            false
        }
    }
}

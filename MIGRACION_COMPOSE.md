# Migración a Jetpack Compose

Esta versión migra **toda la interfaz** de la app a Jetpack Compose, manteniendo la estética
original del fork (colores, densidades, comportamientos) y **sin reescribir la lógica de negocio**:
los mismos ViewModels, providers, descargas, TTS y preferencias siguen funcionando tal cual.

Estado de la verificación en este repo:

- `./gradlew assembleDebug` → **BUILD SUCCESSFUL** (APK debug generado).
- `./gradlew testDebugUnitTest` → **BUILD SUCCESSFUL** (todos los tests unitarios en verde).

## Arquitectura nueva

```
app/src/main/java/com/lagradost/quicknovel/ui/compose/
├── Theme.kt                  # QuickNovelTheme: resuelve los attrs XML del tema en runtime
├── AppNav.kt                 # Puente de navegación para código no-Compose
├── QuickNovelApp.kt          # Shell principal: NavHost + barra inferior + TTS mini player + popup vista previa
├── common/CommonUi.kt        # PosterImage, LoadingPulse, ErrorState, EmptyState, MetaChip, TtsMiniPlayer...
├── biblioteca/               # BibliotecaScreen (DownloadFragment + AnyAdapter + ViewpagerAdapter)
├── explorar/                 # ExplorarScreen (MainPageFragment) + InicioScreen (HomeFragment/BrowseAdapter)
├── busqueda/                 # BusquedaScreen (SearchFragment + adapters)
├── historial/                # HistorialScreen (HistoryFragment + HistoryAdapter)
├── resultado/                # ResultadoScreen (ResultFragment + Chapter/Review adapters + diálogos)
├── ajustes/                  # AjustesScreen (SettingsFragment + settings.xml, mismas claves SharedPreferences)
└── lector/                   # LectorScreen (ReadActivity2: overlays, panel de ajustes, TTS)
```

Pantalla antigua → Composable nueva:

| Legacy | Compose |
|---|---|
| `activity_main.xml` (BottomNavigationView + NavHostFragment) | `QuickNovelApp` (Scaffold + NavigationBar + NavHost) |
| `tts_mini_player.xml` + `TTSMiniPlayerBinder` | `TtsMiniPlayer` (observa `TTSGlobalState.info`) |
| `bottom_preview.xml` + observers de vista previa | `PreviewPopup` (mismo `ResultViewModel` de la actividad) |
| `DownloadFragment` / `HomeFragment` | `BibliotecaScreen` / `InicioScreen` |
| `SearchFragment` / `HistoryFragment` | `BusquedaScreen` / `HistorialScreen` |
| `MainPageFragment` / `ResultFragment` | `ExplorarScreen` / `ResultadoScreen` |
| `SettingsFragment` (preference XML) | `AjustesScreen` (mismas keys, mismos diálogos legacy) |
| `ReadActivity2` (read_main + read_bottom_settings) | `LectorScreen` + `reader_content.xml` (AndroidView) |

## Tema

La app define sus colores como atributos de tema XML (`attrs.xml` + overlays: `AppTheme`,
`AmoledMode`, `AmoledModeLight`, `LightMode`, `MonetMode`, `OverlayPrimaryColor*`). En lugar de
duplicarlos, `QuickNovelTheme` **resuelve esos atributos en runtime** con
`Context.theme.resolveAttribute(...)`, así que cualquier variante de tema o color primario
configurada en Ajustes sigue aplicándose automáticamente a Compose.

`MaterialTheme.colorScheme` (Material 3) se mapea sobre esos mismos colores
(`background = primaryBlackBackground`, `surface = primaryGrayBackground`,
`surfaceVariant = boxItemBackground`, etc.).

> Nota: el proyecto no usa R transitivo (el `R.jar` del módulo solo contiene recursos locales),
> por lo que `colorAccent` y `colorOnPrimary` se resuelven desde `androidx.appcompat.R` y
> `com.google.android.material.R`.

## Navegación

- `androidx.navigation:navigation-compose` con rutas:
  `biblioteca?providerQuery={providerQuery}`, `busqueda?query={query}`, `historial`, `ajustes`,
  `inicio`, `explorar/{url}/{mainCategory}/{orderBy}/{tag}`,
  `resultado/{url}/{apiName}/{startAction}`.
- Las pestañas navegan con la misma semántica del BottomNavigationView antiguo
  (`popUpTo` raíz + `launchSingleTop` + `restoreState`) vía `AppNav.navigateTab`.
- **Puente para código no-Compose**: `MainActivity.navigate(@IdRes, Bundle, NavOptions)`
  sigue existiendo y traduce los ids del grafo XML antiguo (`R.id.global_to_navigation_results`,
  `R.id.navigation_download`, ...) a rutas Compose. Todo el código legacy (providers, migración,
  ResultFragment helpers) que llamaba `activity.navigate(...)` sigue funcionando sin cambios.
- `mobile_navigation.xml` permanece en el repo porque los ids (`R.id.navigation_*`) los usa el
  puente; en runtime ya no hay NavHostFragment.

## Interoperabilidad con legacy

- Los **ViewModels** (`DownloadViewModel`, `SearchViewModel`, `HistoryViewModel`, `MainPageViewModel`,
  `ResultViewModel`, `ReadActivityViewModel`) se consumen con `viewModel()` + `observeAsState()`
  tal cual; no se reescribieron.
- Los **diálogos legacy** (`UIHelper`, `LibraryCategoriesDialog`, `NovelMigration`,
  `BackupUtils`, color picker, WebView login, bottom sheets antiguos) siguen funcionando sobre
  contenido Compose: se lanzan con `LocalContext.current`.
- El **área de texto del lector** (RecyclerView + renderer TTS `ui/roundedbg` + marcadores +
  selección) se conserva intacta dentro de un `AndroidView` inflando el nuevo
  `res/layout/reader_content.xml`; todo el chrome del lector (top bar, panel de ajustes con sus
  5 pestañas, overlays de carga/error/traducción, controles TTS, sleep timer) es Compose.
- `ReadActivity2` mantiene sus statics y callbacks (`readActivity`, `activeViewModel()`,
  `exitReader()`...) para que `TTSGlobalState` y los servicios TTS no cambien.

## Limitaciones conocidas

1. `migrationSource` no viaja por las rutas de Navigation Compose: las fichas abiertas desde
   Compose no muestran el flujo completo "duplicar/migrar" (sigue disponible desde el popup y
   el código legacy). Si se necesita, hay que añadir los extras a `routeResultado`.
2. `PosterImage` (Coil) no añade cabeceras HTTP personalizadas; portadas que dependan de ellas
   (p. ej. RanobeHub) pueden no cargar en Compose igual que con la infraestructura compartida.
   Si aparece el caso, añadir headers al `ImageRequest` de `PosterImage`.
3. En el lector, la barra de sistema ahora es edge-to-edge gestionada por Compose (antes
   `setDecorFitsSystemWindows` alternaba); el texto puede asomar bajo la status bar con los
   menús abiertos (cosmético).
4. El popup de vista previa usa `ModalBottomSheet` (siempre expandido) frente al
   `BottomSheetDialog` original parcial.
5. Las imágenes de las portadas usan `AsyncImage` con crossfade; los `errorDrawable` de
   `UiImage.Image` no se aplican en Compose (se muestra el fondo del contenedor).

## 2ª pasada: corrección de paridad visual

Tras probar la app frente a la versión sin Compose se auditaron pantalla por pantalla los
layouts XML + adapters originales y se corrigieron las diferencias de interfaz. Resumen de
lo corregido (original → compose antiguo → corrección):

**Shell / actividad principal**
1. Barra inferior: se sustituyó el `NavigationBar` de Material3 (píldora indicadora, iconos
   24dp) por una réplica del `BottomNavigationView` original: 70dp, fondo `primaryGrayBackground`,
   solo iconos, item marcado `colorPrimary` / resto `grayTextColor` (`item_select_color`),
   ripple circular sin bordes y la LUPA GRANDE (el vector `search_icon` de 850dp se veía
   enorme en la barra original; ahora se pinta a 64dp frente a 24dp del resto).
2. Explorar vuelve a mostrar la barra inferior (era un destino del NavHost); el item marcado
   se mantiene en la última pestaña usada. La ficha (resultado) la tapa, como el original.
   Se restituyó el margen de 4dp entre el contenido y la barra.
3. Mini reproductor TTS fiel a `tts_mini_player.xml`: tarjeta 56dp radio 16dp con elevación
   8 y sheen, portada 40dp/10dp con icono de relleno de 20dp, título 14sp bold, botones
   40/44/36dp con el círculo `colorPrimary` de play/pausa.
4. Popup de vista previa: fondo `primaryBlackBackground` con esquinas superiores de 16dp
   (`rounded_dialog`), fila con padding 12dp, póster radio 7dp, título con icono de borrado
   centrado, metadatos blancos 14sp (`ResultInfoText`), descripción 14sp con sombra inferior
   y botones `BlackButton`/`WhiteButton` reales (40dp, 15sp bold, icono 20dp).

**Tipografía global**
5. El tema define `AppTextViewStyle` con `@font/google_sans` (Product Sans); ahora
   `QuickNovelTheme` aplica esa familia a TODA la tipografía de MaterialTheme, así que el
   texto de Compose usa la misma letra que los TextView originales.

**Búsqueda**
6. La parrilla de proveedores replica `browse_list_compact.xml`: tarjeta 5dp/2dp con radio
   5dp, icono 40dp (30dp de dibujo) sobre el color propio del proveedor, nombre 14sp que
   envuelve sin límite de líneas y padding lateral 5dp (sin padding vertical).
7. Barra de búsqueda: lupa 16dp (`scaleX/Y 0.65`), texto/hint 18sp, X de limpiar con el
   drawable propio, y la tira gris superior completa.
8. Resultados planos (`search_result_grid.xml`): portada sobre tarjeta gris radio 7dp y el
   nombre DEBAJO (13sp, 2 líneas), margen 2dp fuera y marginBottom 2dp de la tarjeta.
9. Resultados agrupados (`homepage_parent.xml` + `home_result_grid.xml`): cabecera con
   flecha blanca de 30dp y tarjeta 114x180 con el título ENCIMA en negrita sobre
   `title_shadow` (degradado a `primaryBlackBackground`), margen 2dp fuera.
10. Se eliminaron los estados inventados de carga/error/vacío: el original deja la pantalla
    en blanco (solo gira el spinner de la barra). El sheet "mostrar más" usa
    `rounded_dialog` (16dp arriba) y su recycler sin paddings.

**Inicio / Explorar**
11. Parrilla de iconos de inicio con tarjeta de icono a 2dp de radio + sombra (CardView
    por defecto), icono 30dp dentro de caja de 40dp, nombre completo sin límite de líneas.
12. Explorar: tarjetas con el nombre DEBAJO (no encima), portadas con la altura real
    `(ancho/columnas)/0.68`, cabeceras y píldoras de los desplegables según los estilos
    `DropdownButton`/`NiceButton`, X de limpiar, spinner/lupa reubicados, y los filtros
    nativos (`RankingFilterView`/`FilterCarouselView` + chip de género) reutilizados vía
    `AndroidView` con la misma decisión que tomaba `MainPageFragment`. Pantalla de error
    réplica de `mainpage_loading_error` (botón blanco "Retry connection…" + botón negro
    "Open In Browser") con reconexión y abrir en navegador funcionales.

**Biblioteca**
13. Fiel a `fragment_downloads.xml`: pestañas centradas con min-width 72dp e indicador
    blanco (TabLayout con `tabGravity=center`), ExtendedFAB M2 (radio 4dp, texto 14sp bold),
    buscador con los drawables propios, tarjetas con márgenes/paddings/offsets exactos
    (7dp/4dp, barra recortada, "+N" 14sp, spinner en caja `download_add_bg`), iconos de
    estado al 60%, columna de texto a 130dp del borde, barra de selección con elevación 8dp
    y reparto de acciones como `updateSelectionActionWidths`, mini reproductor duplicado
    dentro de la pantalla como el layout, diálogos legacy.

**Historial**
14. Filas de 100dp con iconos reales (bookmark 40dp, delete 60dp, play 40dp+5dp, todos con
    `scaleX/Y 0.6`), título 14sp, texto de capítulos 14sp/3 líneas sin elipsis, portada
    desenfocada con `BlurTransformation` + velo cuando está censurada, estado vacío con los
    offsets del XML, FAB sin elevación y diálogo "Abrir enlace" con `dialog__window_background`.

**Ajustes**
15. Look de `PreferenceFragmentCompat`: cabeceras de categoría `#008577` 14sp, iconos
    blancos sin re-escalar (hasta 48dp), columna de icono de 56dp+8dp, filas de 48dp mínimo
    con bloque de texto con 16dp vertical, resúmenes 14sp, sin resúmenes inventados para las
    preferencias que no los tienen, y el espaciador de la primera categoría vacía.

**Ficha (Resultado)**
16. `colorAccent` en proveedor/autor/bordes de tags, póster con sombra 10dp, chips a
    28/32dp con `whiteText`/`blackText`, separador de descarga parcial DISCONTINUO
    (`stroke_line`), pestañas scrollables de 40dp con min-width 72dp, barra de acciones
    con iconos blancos 24dp y textos 16sp, capítulos con los insets del scroll padding,
    reseñas 14sp con borde en el avatar, pestaña de sustitución con labels flotantes y el
    orden original de los radios, error réplica de `result_loading_error`.

**Lector**
17. Píldoras y sliders según `read_main.xml`/`read_bottom_settings.xml`: pestañas con la
    píldora blanca de 30dp, filas únicas con iconos (traducción, voz), sliders con iconos a
    los lados y thumb cápsula blanco con ticks, círculos de color con borde 2dp
    `colorPrimary` siempre y alpha 200/50 según selección, botón de tipo de lectura con
    `swipe_vertical_24px` y reset por pulsación larga, `BlackButton`/`WhiteButton` con
    radio 4dp y márgenes 5dp, y los fondos de menús en `primaryBlackBackground`.

## Código legacy que se puede eliminar más adelante

En runtime ya no se usan (pero se conservan porque el puente y algunos helpers legacy siguen
compilando contra ellos): `activity_main.xml`, `bottom_nav_menu.xml`, los fragments/adapters
antiguos (`ui/home`, `ui/search`, `ui/history`, `ui/mainpage`, `ui/download` fragments y adapters,
`ui/result` fragments) y sus layouts. Para limpiarlos: borrar fragment+adapter+layout juntos y
quitar las referencias cruzadas que aún existan (p. ej. `DownloadFragment.DownloadDataLoaded` se
usa para tipar el popup; muévelo a un archivo de datos antes de borrar el fragment).
`mobile_navigation.xml` debe conservarse mientras exista el puente por ids.

## Gradle

- Kotlin 2.3.0 + plugin `org.jetbrains.kotlin.plugin.compose` (misma versión que Kotlin).
- BOM `androidx.compose:compose-bom:2025.05.01`, Material3, foundation, `runtime-livedata`
  (para `observeAsState`), `activity-compose:1.10.1`, `navigation-compose:2.9.6`,
  `coil-compose:3.3.0` (coherente con el Coil 3 ya usado por la app).
- `buildFeatures { compose = true }`; minSdk sigue en 21 (Compose funciona en API 21+).
- `onNewIntent` pasó de `Intent?` a `Intent` (firma no nula de `ComponentActivity` en
  `androidx.activity` 1.10+).

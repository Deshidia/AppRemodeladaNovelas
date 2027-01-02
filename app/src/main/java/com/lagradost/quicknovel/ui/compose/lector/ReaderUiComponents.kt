package com.lagradost.quicknovel.ui.compose.lector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.QNTheme
import kotlin.math.roundToInt

/**
 * Piezas pequeñas compartidas por todas las pestañas del panel de ajustes del lector.
 * Replican el estilo de read_bottom_settings.xml (BlackButton, WhiteButton,
 * WhiteCheckmark, SettingsSliderTheme...) con los colores del tema.
 */

/** Radio de las esquinas de NiceButton (dimen rounded_button_radius de dimens.xml). */
private val ReaderButtonShape = RoundedCornerShape(4.dp)

/** Botón "BlackButton" del styles.xml: 40dp de alto, margen horizontal 5dp, esquinas de
 *  4dp, fondo iconGrayBackground con borde y texto textColor, texto 15sp bold e icono 20dp.
 *  [onClick] se pasa al final para poder usar trailing lambda; [onLongClick] se pasa al
 *  setOnLongClickListener del MaterialButton (p. ej. reset). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReaderSettingsButton(
    text: String,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .padding(horizontal = 5.dp) // marginStart/End de NiceButton
            .fillMaxWidth() // android:layout_width="match_parent" del MaterialButton
            .height(40.dp)
            .clip(ReaderButtonShape)
            .background(colors.iconGrayBackground)
            // BlackButton (NiceButton) no define strokeWidth: MaterialButton NO pinta
            // borde por defecto -> sin borde, como el original
            // rippleColor = ?attr/textColor del estilo BlackButton (NiceButton): ripple
            // opaco #E9EAEE, no el translúcido por defecto de M3
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.textColor),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = colors.textColor,
                    modifier = Modifier.size(20.dp),
                )
                // iconPadding por defecto de MaterialButton (mtrl_btn_icon_padding)
                Spacer(Modifier.size(12.dp))
            }
            Text(
                text = text,
                color = colors.textColor,
                // NiceButton define android:textSize="15sp" (styles.xml), que gana a los
                // 14sp del textAppearance de Widget.MaterialComponents.Button
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Botón "WhiteButton" (Aplicar): fondo textColor, texto e icono iconGrayBackground.
 *  [onClick] se pasa al final para poder usar trailing lambda. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReaderSettingsPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .padding(horizontal = 5.dp) // marginStart/End de NiceButton
            .fillMaxWidth() // android:layout_width="match_parent" del MaterialButton
            .height(40.dp)
            .clip(ReaderButtonShape)
            .background(colors.textColor)
            // WhiteButton define strokeColor pero NO strokeWidth: MaterialButton sólo pinta
            // el borde con strokeWidth > 0, así que el original no tenía borde visible
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                // rippleColor = ?attr/primaryBlackBackground del estilo WhiteButton
                indication = ripple(color = colors.primaryBlackBackground),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = colors.iconGrayBackground,
                    modifier = Modifier.size(20.dp),
                )
                // iconPadding por defecto de MaterialButton (mtrl_btn_icon_padding)
                Spacer(Modifier.size(12.dp))
            }
            Text(
                text = text,
                color = colors.iconGrayBackground,
                // NiceButton define android:textSize="15sp" (styles.xml)
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * Checkbox estilo "WhiteCheckmark": texto 16sp con textColor y casilla blanca
 * (buttonTint=white, buttonIconTint=primaryBlackBackground). Toda la fila es clickable,
 * como el MaterialCheckBox original.
 */
@Composable
internal fun ReaderCheckRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = QNTheme.colors
    Row(
        // El WhiteCheckmark original era un MaterialCheckBox con estilo match_parent
        // (styles.xml: android:layout_width=match_parent): la fila ENTERA es el objetivo
        // táctil y muestra el ripple acotado de colorControlHighlight (= ?attr/textColor
        // opaco) al pulsarla
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.textColor),
            ) { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.white,
                uncheckedColor = colors.white,
                checkmarkColor = colors.primaryBlackBackground,
            ),
        )
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/**
 * Etiqueta de slider/ajuste (16sp): si [onReset] es null se muestra como texto plano
 * (sin menú de reset), como los TextView que no tenían popupMenu en el layout antiguo.
 * El espaciado vertical lo ponen los Call sites (el marginTop del TextView original).
 */
@Composable
internal fun ReaderResetLabel(
    text: String,
    onReset: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = (
                if (onReset != null) {
                    Modifier
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { menuOpen = true }
                } else {
                    Modifier
                }
                ),
        )
        if (onReset != null) {
            ReaderResetDropdownMenu(
                expanded = menuOpen,
                onDismiss = { menuOpen = false },
                onReset = onReset,
            )
        }
    }
}

/**
 * Menú "Reset to default" (el popupMenu del layout antiguo): fondo primaryBlackBackground
 * (estilo PopupMenu del styles.xml) y texto textColor.
 */
@Composable
internal fun ReaderResetDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
) {
    val colors = QNTheme.colors
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = colors.primaryBlackBackground,
    ) {
        DropdownMenuItem(
            text = { Text(text = stringResource(R.string.reset_value), color = colors.textColor) },
            onClick = {
                onDismiss()
                onReset()
            },
        )
    }
}

/** Fila "etiqueta (con reset) + slider" con los iconos de los extremos que ponía
 *  read_bottom_settings.xml (icon_speed_slow/icon_speed_fast etc.): etiqueta 16sp encima
 *  y el slider debajo con iconos blancos de 24dp a los lados. Cuando el slider original no
 *  tenía iconos (los sliders de AI) se pasan null y queda solo la pista. */
@Composable
internal fun ReaderSliderRow(
    label: String,
    value: Float,
    valueFrom: Float,
    valueTo: Float,
    stepSize: Float,
    onValueChange: (Float) -> Unit,
    onReset: (() -> Unit)? = null,
    slowIconRes: Int? = null,
    fastIconRes: Int? = null,
    labelTopPadding: Int = 15,
    rowTopPadding: Int = 15,
) {
    val colors = QNTheme.colors
    ReaderResetLabel(
        text = label,
        onReset = onReset,
        modifier = Modifier.padding(top = labelTopPadding.dp),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = rowTopPadding.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (slowIconRes != null) {
            Icon(
                painter = painterResource(slowIconRes),
                contentDescription = null,
                tint = colors.white,
                modifier = Modifier.size(24.dp),
            )
        }
        ReaderStyledSlider(
            value = value.coerceIn(valueFrom, valueTo),
            onValueChange = onValueChange,
            valueFrom = valueFrom,
            valueTo = valueTo,
            stepSize = stepSize,
            modifier = Modifier
                .weight(1f)
                // layout_marginStart/End 30dp del SettingsSliderTheme
                .padding(horizontal = 30.dp),
        )
        if (fastIconRes != null) {
            Icon(
                painter = painterResource(fastIconRes),
                contentDescription = null,
                tint = colors.white,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * Slider con el estilo SettingsSliderTheme del styles.xml: track de 10dp (activa blanca,
 * inactiva primaryGrayBackground), thumb cápsula vertical de 10x20dp blanco y ticks de 2dp
 * (activos primaryGrayBackground, inactivos blancos). Se dibuja a mano porque el Slider de
 * Material3 por defecto usa un track de 4dp y un thumb circular teñido con el primario.
 */
@Composable
private fun ReaderStyledSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueFrom: Float,
    valueTo: Float,
    stepSize: Float,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    val steps = (((valueTo - valueFrom) / stepSize).roundToInt() - 1).coerceAtLeast(0)
    val fraction = ((value - valueFrom) / (valueTo - valueFrom)).coerceIn(0f, 1f)
    // el thumb del styles.xml viaja con su centro desde thumbRadius hasta width - thumbRadius
    val thumbWidth = 10.dp
    // labelBehavior FLOATING por defecto del Slider de Material: al arrastrar aparece la
    // etiqueta flotante con el valor sobre el thumb
    var dragging by remember { mutableStateOf(false) }
    val label = if (stepSize >= 1f) value.roundToInt().toString() else "%.1f".format(value)
    BoxWithConstraints(
        modifier = modifier
            // el Material Slider original ocupaba ~48dp de alto (área táctil completa)
            .height(48.dp)
            .pointerInput(valueFrom, valueTo, stepSize) {
                // mismo snap a los ticks que hacía el Slider de Material con stepSize
                fun snappedValue(fractionTouched: Float): Float {
                    val raw = valueFrom + fractionTouched * (valueTo - valueFrom)
                    val tick = ((raw - valueFrom) / stepSize).roundToInt()
                    return (valueFrom + tick * stepSize).coerceIn(valueFrom, valueTo)
                }
                detectTapGestures { position ->
                    val touched = (position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onValueChange(snappedValue(touched))
                }
            }
            .pointerInput(valueFrom, valueTo, stepSize) {
                fun snappedValue(fractionTouched: Float): Float {
                    val raw = valueFrom + fractionTouched * (valueTo - valueFrom)
                    val tick = ((raw - valueFrom) / stepSize).roundToInt()
                    return (valueFrom + tick * stepSize).coerceIn(valueFrom, valueTo)
                }
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, _ ->
                    val touched = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onValueChange(snappedValue(touched))
                    change.consume()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val thumbRadius = thumbWidth / 2
        // pista del slider (10dp de alto): inactiva primaryGrayBackground y activa blanca
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        ) {
            val trackHeight = 10.dp.toPx()
            val yCenter = size.height / 2f
            val topLeft = Offset(0f, yCenter - trackHeight / 2f)
            val trackSize = Size(size.width, trackHeight)
            val radius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
            drawRoundRect(
                color = colors.primaryGrayBackground,
                topLeft = topLeft,
                size = trackSize,
                cornerRadius = radius,
            )
            drawRoundRect(
                color = colors.white,
                topLeft = topLeft,
                size = Size(trackSize.width * fraction, trackHeight),
                cornerRadius = radius,
            )
            // ticks de Material (2dp) en cada paso intermedio, dentro del recorrido del thumb
            if (steps > 0) {
                val tickRadius = 1.dp.toPx()
                val inset = thumbRadius.toPx()
                val span = size.width - 2 * inset
                for (i in 1..steps) {
                    val x = inset + span * i / (steps + 1f)
                    drawCircle(
                        color = if (x <= inset + span * fraction) colors.primaryGrayBackground
                        else colors.white,
                        radius = tickRadius,
                        center = Offset(x, yCenter),
                    )
                }
            }
        }
        // thumb cápsula de 10x20dp blanco (thumbRadius 5dp + thumbHeight 20dp del tema)
        Box(
            modifier = Modifier
                // el Box padre centra a sus hijos: el desplazamiento debe partir del inicio
                .align(Alignment.CenterStart)
                .offset(x = ((maxWidth - thumbWidth) * fraction))
                .size(width = thumbWidth, height = 20.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(colors.white),
        )
        // etiqueta flotante del Slider de Material (mtrl_slider_label_background:
        // colorPrimary, radio 2dp, texto blanco) mientras se arrastra, centrada sobre el
        // thumb y flotando por encima de la pista
        if (dragging) {
            var bubbleWidth by remember { mutableIntStateOf(0) }
            val thumbCenter = (maxWidth - thumbWidth) * fraction + thumbWidth / 2
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        IntOffset(
                            thumbCenter.roundToPx() - bubbleWidth / 2,
                            (-8).dp.roundToPx()
                        )
                    }
                    .onSizeChanged { bubbleWidth = it.width }
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.colorPrimary)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = label,
                    color = colors.white,
                    fontSize = 12.sp
                )
            }
        }
    }
}

/**
 * Uno de los círculos de color de lectura (color_round_checkmark.xml + updateImages() de la
 * actividad antigua): círculo de 50dp con el borde de 2dp colorPrimary SIEMPRE visible.
 *  - preset seleccionado: check de 30dp colorPrimary y alpha 200/255;
 *  - preset no seleccionado: sin check y alpha 50/255;
 *  - custom: "+" (o el check apagado si [isSelected], que para el custom significa "la
 *    selección actual es un preset") y alpha 200/255 salvo cuando [isSelected].
 * [onClick] se pasa al final para poder usar trailing lambda.
 */
@Composable
internal fun ReaderColorCircle(
    backgroundColor: Color,
    isSelected: Boolean,
    isCustom: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    // updateImages(): el imageAlpha del original SOLO atenúa el src (color_selection_outline,
    // el anillo): 200/255 seleccionado y 50/255 no seleccionado. El fondo (color_selection
    // tintado) y el icono del foreground siempre son opacos.
    val ringAlpha = if (isCustom) {
        if (isSelected) 50f / 255f else 200f / 255f
    } else {
        if (isSelected) 200f / 255f else 50f / 255f
    }
    val iconRes = when {
        // custom: "+" cuando la selección actual es un PRESET (foundCurrentColor del
        // updateImages original) y "✓" cuando el custom es la selección activa
        isCustom && isSelected -> R.drawable.ic_baseline_add_24
        // los presets no seleccionados no enseñan nada (foregroundTint transparente)
        !isCustom && !isSelected -> null
        else -> R.drawable.ic_baseline_check_24
    }
    Box(
        modifier = modifier
            .size(50.dp)
            .clip(CircleShape)
            .background(backgroundColor) // fondo SIEMPRE opaco (el alpha solo va al anillo)
            .border(
                // color_selection_outline: stroke 2dp colorPrimary, atenuado con el imageAlpha
                border = BorderStroke(
                    width = 2.dp,
                    color = colors.colorPrimary.copy(alpha = ringAlpha),
                ),
                shape = CircleShape,
            )
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = stringResource(R.string.reading_color),
                tint = colors.colorPrimary,
                // color_round_checkmark.xml: el foreground de los presets es el layer-list
                // color_selection_check (30dp); el "+" / "✓" del círculo custom lo asignaba
                // updateImages() directamente (ic_baseline_add_24 / ic_baseline_check_24)
                // -> tamaño natural de 24dp
                modifier = Modifier.size(if (isCustom) 24.dp else 30.dp),
            )
        }
    }
}

/**
 * Botón circular de 47dp (nav_button_circle: círculo negro con ripple) para los botones de
 * capítulo anterior/siguiente a los lados de la píldora del menú inferior.
 */
@Composable
internal fun ReaderRoundIconButton(
    iconRes: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .size(47.dp)
            .clip(CircleShape)
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                // nav_button_circle: ripple blanco al 25% (#40FFFFFF)
                indication = ripple(color = Color(0x40FFFFFF)),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = colors.white,
            // los ImageButton de 47dp usaban padding 10dp: el GLYPH era el vector de 24dp
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Botón cuadrado de 57dp dentro de la píldora negra (nav_pill_bg) del menú inferior:
 * rotar, TTS, capítulos, ajustes y los controles del TTS. Icono blanco, padding 13dp.
 */
@Composable
internal fun ReaderPillIconButton(
    iconRes: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .size(57.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                // ripple_regular: ripple blanco a plena opacidad (?attr/white)
                indication = ripple(color = colors.white),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = colors.white,
            // los ImageButton de 57dp usaban padding 13dp con scaleType centerInside:
            // el GLYPH se dibujaba al tamaño natural del vector (24dp)
            modifier = Modifier.size(24.dp),
        )
    }
}

package com.lagradost.quicknovel.util

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Censura por PIXELADO: reduce la imagen a un mosaico de [pixelBlocks] bloques en su
 * lado corto y la vuelve a ampliar con el filtro desactivado, dejando el clásico
 * mosaico de píxeles grandes (no es un blur: los bloques son duros y visibles).
 *
 * Con el valor por defecto el mosaico es tan grueso que la portada deja de ser
 * reconocible. Se usa en las tarjetas de la biblioteca de las categorías
 * protegidas con huella mientras siguen bloqueadas.
 */
class PixelationTransformation(
    private val pixelBlocks: Int = 18
) : Transformation() {

    override val cacheKey: String = "${javaClass.name}-$pixelBlocks"

    override suspend fun transform(
        input: Bitmap,
        size: Size
    ): Bitmap = withContext(Dispatchers.IO) {
        val longSide = input.width.coerceAtLeast(input.height)
        if (longSide <= pixelBlocks) {
            // Imagen ya minúscula: el mosaico no aportaría nada.
            return@withContext input
        }

        val ratio = input.width.toFloat() / input.height.toFloat()
        val (smallW, smallH) = if (ratio >= 1f) {
            pixelBlocks to (pixelBlocks / ratio).roundToInt().coerceAtLeast(1)
        } else {
            (pixelBlocks * ratio).roundToInt().coerceAtLeast(1) to pixelBlocks
        }

        // 1) Bajar sin filtro (aliasing = datos descartados, sin información sobrante)
        // 2) Subir sin filtro = bloques duros de píxel
        val small = input.scale(smallW, smallH, false)
        val pixelated = small.scale(input.width, input.height, false)
        if (pixelated != small) {
            small.recycle()
        }
        pixelated
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return other is PixelationTransformation && pixelBlocks == other.pixelBlocks
    }

    override fun hashCode(): Int = 31 * pixelBlocks.hashCode() + javaClass.hashCode()
}

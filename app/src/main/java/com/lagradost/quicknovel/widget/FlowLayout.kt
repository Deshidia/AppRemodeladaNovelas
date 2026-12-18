package com.lagradost.quicknovel.widget

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.core.view.marginEnd
import com.lagradost.quicknovel.R
import kotlin.math.max

class FlowLayout : ViewGroup {
    var itemSpacing: Int = 0

    constructor(context: Context?) : super(context)

    @SuppressLint("CustomViewStyleable")
    internal constructor(c: Context, attrs: AttributeSet?) : super(c, attrs) {
        val t = c.obtainStyledAttributes(attrs, R.styleable.FlowLayout_Layout)
        itemSpacing = t.getDimensionPixelSize(R.styleable.FlowLayout_Layout_itemSpacing, 0);
        t.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val realWidth = MeasureSpec.getSize(widthMeasureSpec)
        // El ancho que pueden ocupar los hijos es el del holder menos su padding propio;
        // si no se resta, la última fila se pasa y se corta por la derecha.
        val usableWidth = realWidth - paddingLeft - paddingRight
        var currentHeight = 0
        var currentWidth = 0
        var currentChildHookPointx = 0
        var currentChildHookPointy = 0
        val childCount = this.childCount
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            val childWidth = child.measuredWidth
            val childHeight = child.measuredHeight

            //check if child can be placed in the current row, else go to next line
            if (currentChildHookPointx + childWidth - child.marginEnd - child.paddingEnd > usableWidth) {
                //new line
                currentWidth = max(currentWidth, currentChildHookPointx)

                //reset for new line: la fila nueva empieza en la altura YA ocupada por las
                //filas anteriores (currentHeight). Sumar la altura del propio hijo que salta
                //lo empujaba más abajo de lo que después medía el holder y quedaba recortado
                //(invisible) cuando los hijos miden distinto.
                currentChildHookPointx = 0
                currentChildHookPointy = currentHeight
            }
            currentHeight = max(currentHeight, currentChildHookPointy + childHeight)
            val nextChildHookPointx =
                currentChildHookPointx + childWidth + if (childWidth == 0) 0 else itemSpacing

            val nextChildHookPointy = currentChildHookPointy
            val lp = child.layoutParams as LayoutParams
            lp.x = currentChildHookPointx
            lp.y = currentChildHookPointy
            currentChildHookPointx = nextChildHookPointx
            currentChildHookPointy = nextChildHookPointy
        }
        currentWidth = max(currentChildHookPointx, currentWidth)
        // La altura/anchura medidas deben incluir el padding del holder; sin esto, el
        // contenido empieza pegado al borde superior (por el layout de abajo) y el
        // primer chip queda rozando —y a la vista, cortado por— la fila anterior.
        setMeasuredDimension(
            resolveSize(currentWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(currentHeight + paddingTop + paddingBottom, heightMeasureSpec)
        )
    }

    override fun onLayout(b: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        //call layout on children
        val childCount = this.childCount
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as LayoutParams
            // Los hijos se colocan dentro del padding: sin el desplazamiento, el primero
            // se pinta sobre el borde superior del holder y parece recortado.
            child.layout(
                paddingLeft + lp.x,
                paddingTop + lp.y,
                paddingLeft + lp.x + child.measuredWidth,
                paddingTop + lp.y + child.measuredHeight
            )
        }
    }

    override fun generateLayoutParams(attrs: AttributeSet): LayoutParams {
        return LayoutParams(context, attrs)
    }

    override fun generateDefaultLayoutParams(): LayoutParams {
        return LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun generateLayoutParams(p: ViewGroup.LayoutParams): LayoutParams {
        return LayoutParams(p)
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams): Boolean {
        return p is LayoutParams
    }

    class LayoutParams : MarginLayoutParams {
        var spacing = -1
        var x = 0
        var y = 0

        @SuppressLint("CustomViewStyleable")
        internal constructor(c: Context, attrs: AttributeSet?) : super(c, attrs) {
            val t = c.obtainStyledAttributes(attrs, R.styleable.FlowLayout_Layout)
            spacing = 0 //t.getDimensionPixelSize(R.styleable.FlowLayout_Layout_layout_space, 0);
            t.recycle()
        }

        internal constructor(width: Int, height: Int) : super(width, height) {
            spacing = 0
        }

        constructor(source: MarginLayoutParams?) : super(source)
        internal constructor(source: ViewGroup.LayoutParams?) : super(source)
    }
}
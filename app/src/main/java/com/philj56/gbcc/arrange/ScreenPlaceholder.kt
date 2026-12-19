package com.philj56.gbcc.arrange

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

class ScreenPlaceholder : AppCompatImageView {
    var aspectWidth = 160
    var aspectHeight = 144

    constructor(context: Context) : super(context) {
        setMeasuredDimension(aspectWidth, aspectHeight)
        layoutParams = ViewGroup.LayoutParams(aspectWidth, aspectHeight)
    }

    constructor(context: Context, attributeSet: AttributeSet) : super(context, attributeSet) {
        setMeasuredDimension(aspectWidth, aspectHeight)
        layoutParams = ViewGroup.LayoutParams(aspectWidth, aspectHeight)
    }

    fun setAspectRatio(width: Int, height: Int) {
        aspectWidth = width
        aspectHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)

        var width = 0
        var height = 0

        when (widthMode) {
            MeasureSpec.EXACTLY -> width = widthSize
            MeasureSpec.AT_MOST -> Unit
            MeasureSpec.UNSPECIFIED -> width = aspectWidth
        }

        when (heightMode) {
            MeasureSpec.EXACTLY -> height = heightSize
            MeasureSpec.AT_MOST -> Unit
            MeasureSpec.UNSPECIFIED -> height = aspectHeight
        }

        if (width == 0 && height == 0) {
            if (aspectWidth == 160 && aspectHeight == 144) {
                val scale = min(widthSize / aspectWidth, heightSize / aspectHeight)
                if (scale > 0) {
                    width = aspectWidth * scale
                    height = aspectHeight * scale
                } else {
                    val fScale = min(widthSize.toFloat() / aspectWidth, heightSize.toFloat() / aspectHeight)
                    width = (aspectWidth * fScale).toInt()
                    height = (aspectHeight * fScale).toInt()
                }
            } else {
                val fScale = min(widthSize.toFloat() / aspectWidth, heightSize.toFloat() / aspectHeight)
                width = (aspectWidth * fScale).toInt()
                height = (aspectHeight * fScale).toInt()
            }
        } else if (width == 0) {
            width = (height * aspectWidth) / aspectHeight
        } else if (height == 0) {
            height = (width * aspectHeight) / aspectWidth
        }

        setMeasuredDimension(width, height)
    }
}

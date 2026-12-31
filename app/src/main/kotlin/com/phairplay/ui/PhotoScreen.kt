package com.phairplay.ui

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import com.phairplay.util.Logger
import com.phairplay.util.SafeBitmapDecoder

/**
 * PhotoScreen — Full-screen ImageView for AirPlay `/photo` sharing.
 */
class PhotoScreen @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val imageView = ImageView(context).apply {
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(
            imageView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER
            }
        )
    }

    fun showPhoto(bytes: ByteArray): Boolean {
        // Untrusted payload: check the announced size before allocating (SEC-02).
        val bitmap = SafeBitmapDecoder.decode(bytes)
        if (bitmap == null) {
            Logger.w("PhotoScreen: photo payload rejected — not a picture, or beyond decode limits")
            return false
        }

        imageView.setImageBitmap(bitmap)
        return true
    }

    fun clearPhoto() {
        imageView.setImageDrawable(null)
    }
}

package io.github.mumtazaziz.scrcpy.ui

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceView
import io.github.mumtazaziz.scrcpy.protocol.Size

/** A surface as big as possible while preserving the aspect ratio of the video. */
class AspectRatioSurfaceView(context: Context, attrs: AttributeSet?) : SurfaceView(context, attrs) {
    var videoSize: Size? = null
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
        val maxHeight = MeasureSpec.getSize(heightMeasureSpec)
        val video = videoSize
        if (video == null) {
            setMeasuredDimension(maxWidth, maxHeight)
        } else if (maxWidth.toLong() * video.height <= maxHeight.toLong() * video.width) {
            setMeasuredDimension(maxWidth, (maxWidth.toLong() * video.height / video.width).toInt())
        } else {
            setMeasuredDimension((maxHeight.toLong() * video.width / video.height).toInt(), maxHeight)
        }
    }
}

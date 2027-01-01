package dev.zeroinput.ime.settings

import android.graphics.Bitmap
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.ime.ui.ZeroInputView

/** View-scoped ownership: cancelling a binding prevents late image delivery to a replacement view. */
internal class KeyboardAppearanceBinding(
    private val load: (KeyboardAppearance, (Bitmap?) -> Unit) -> AutoCloseable,
) : AutoCloseable {
    constructor(store: KeyboardBackgroundStore) : this(store::load)
    private var request: AutoCloseable? = null
    private var bitmap: Bitmap? = null
    private var revision = 0L
    private var target: ZeroInputView? = null
    private var loaded: KeyboardAppearance? = null
    private var completion: (Boolean) -> Unit = {}

    fun apply(view: ZeroInputView, appearance: KeyboardAppearance, completed: (Boolean) -> Unit = {}) {
        val previous = loaded
        val sameImage = previous?.imageRevision == appearance.imageRevision &&
            previous.background == appearance.background && previous.backgroundBlur == appearance.backgroundBlur &&
            previous.material == appearance.material
        val needsImage = appearance.background == KeyboardBackground.IMAGE && appearance.imageRevision.isNotEmpty()
        val reuse = sameImage && (!needsImage || bitmap != null || request != null)
        completion = completed
        if (!reuse) {
            revision++
            request?.close()
            request = null
        }
        val replacing = target !== view
        if (replacing) previous?.let { target?.applyBackgroundImage(it, null) }
        target = view
        loaded = appearance
        // Apply the key geometry now, using the old pixels or the palette while decoding.
        if (replacing || previous != appearance || request == null) {
            view.applyAppearance(appearance, if (needsImage) bitmap else null)
        }
        if (!needsImage) {
            bitmap?.recycle(); bitmap = null
        }
        if (!needsImage || reuse) {
            if (request == null) completed(true)
            return
        }
        val token = revision
        val started = load(appearance) { result ->
            val current = target
            if (revision != token || current == null) {
                if (result !== bitmap) result?.recycle()
                return@load
            }
            revision++
            request = null
            val previousBitmap = bitmap
            bitmap = result
            // Rebinding the key panel here would cancel a press that began during decoding.
            current.applyBackgroundImage(loaded ?: appearance, result)
            previousBitmap?.recycle()
            completion(result != null)
        }
        // A synchronous failure must not leave a completed request marked as in flight.
        if (revision == token) request = started else started.close()
    }

    override fun close() {
        revision++
        request?.close(); request = null
        // Drop the drawable before recycling its exclusively-owned pixels.
        loaded?.let { target?.applyBackgroundImage(it, null) }
        target = null
        loaded = null
        completion = {}
        bitmap?.recycle(); bitmap = null
    }
}

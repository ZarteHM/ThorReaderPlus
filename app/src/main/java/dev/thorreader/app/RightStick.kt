package dev.thorreader.app

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs

internal fun rightStickFor(dispatch: (KeyEvent) -> Boolean) = RightStick { code, down ->
    dispatch(KeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code))
}

/** One held d-pad key. A change of direction releases the old key first. */
internal class RightStick(private val send: (Int, Boolean) -> Unit) {
    private var held = 0

    fun move(x: Float, y: Float) {
        val next = when {
            abs(x) >= 0.5f && abs(x) >= abs(y) -> if (x > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            abs(y) >= 0.5f -> if (y > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            held == KeyEvent.KEYCODE_DPAD_RIGHT && x > 0.3f -> held
            held == KeyEvent.KEYCODE_DPAD_LEFT && x < -0.3f -> held
            held == KeyEvent.KEYCODE_DPAD_DOWN && y > 0.3f -> held
            held == KeyEvent.KEYCODE_DPAD_UP && y < -0.3f -> held
            else -> 0
        }
        if (held == next) return
        val old = held
        held = next
        if (old != 0) send(old, false)
        if (next != 0) send(next, true)
    }

    fun release() = move(0f, 0f)

    fun motion(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_CLASS_JOYSTICK)) return
        if (event.actionMasked != MotionEvent.ACTION_MOVE || ThorApp.instance.session == null) return release()
        move(event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ))
    }
}

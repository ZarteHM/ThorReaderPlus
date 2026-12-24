package dev.thorreader.app

/**
 * A press that closed something at once (B on the reader menu or the page slider): its release is for
 * nothing else, or it would also stop the listening or close the search behind.
 */
internal class TakenPress {
    private var taken = false

    fun take() {
        taken = true
    }

    /**
     * Every event of the button, before anything else: true for the release of a press that was taken.
     * A new press forgets it, so a release that never came can't swallow the next one.
     */
    fun swallows(down: Boolean, repeat: Int): Boolean {
        if (down) {
            if (repeat == 0) taken = false
            return false
        }
        return taken.also { taken = false }
    }
}

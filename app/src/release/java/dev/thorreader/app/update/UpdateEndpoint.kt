package dev.thorreader.app.update

import android.content.Context

/** Where updates come from: GitHub, and nothing else (debug builds have their own copy of this). */
internal object UpdateEndpoint {
    @Suppress("UNUSED_PARAMETER")
    fun server(context: Context): UpdateServer = UpdateServer.GITHUB
}

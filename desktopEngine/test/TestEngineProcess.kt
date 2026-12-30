package org.uci.proxy.desktop

import kotlinx.coroutines.Job

/** Un [EngineProcess] de prueba: está vivo mientras [alive] diga que sí, y destruirlo llama a [onDestroy]. */
internal class TestEngineProcess(private val alive: () -> Boolean, private val onDestroy: () -> Unit = {}) : EngineProcess {
    override val isAlive: Boolean get() = alive()

    override fun destroy() = onDestroy()

    companion object {
        /** Un «motor» que es una corrutina de la prueba: vive lo que ella y destruirlo la cancela. */
        fun of(job: Job) = TestEngineProcess(alive = { job.isActive }, onDestroy = { job.cancel() })

        /** Un proceso que terminó sin llegar a ser el motor, como `osascript` al cancelar la contraseña. */
        fun ended() = TestEngineProcess(alive = { false })

        /** Un proceso que sigue vivo y al que destruir no le hace nada. */
        fun running() = TestEngineProcess(alive = { true })
    }
}

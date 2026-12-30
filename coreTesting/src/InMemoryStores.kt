package org.uci.proxy.core.fakes

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.port.DataProtectionException
import org.uci.proxy.core.port.DataProtector
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.SecretStore

/** Un [KeyValueStore] en memoria. Se puede usar desde varios hilos a la vez. */
class InMemoryKeyValueStore : KeyValueStore {
    private val lock = SynchronizedObject()
    private val stored = mutableMapOf<String, String>()

    /** Copia de lo guardado ahora. */
    val values: Map<String, String> get() = synchronized(lock) { stored.toMap() }

    override fun getString(key: String): String? = synchronized(lock) { stored[key] }

    override fun putString(key: String, value: String) = synchronized(lock) {
        stored[key] = value
    }

    override fun remove(key: String) {
        synchronized(lock) { stored.remove(key) }
    }
}

class InMemorySecretStore : SecretStore {
    val secrets = mutableMapOf<String, String>()
    var failOnPut = false

    override fun put(key: String, value: String) {
        check(!failOnPut) { "almacén seguro no disponible" }
        secrets[key] = value
    }

    override fun get(key: String): String? = secrets[key]

    override fun remove(key: String) {
        secrets.remove(key)
    }
}

class RecordingLogger : Logger {
    val entries = mutableListOf<Pair<LogLevel, String>>()

    override fun log(level: LogLevel, tag: String, message: String) {
        entries += level to message
    }
}

/** "Cifra" invirtiendo los bytes: basta para comprobar que el almacén no guarda el texto en claro. */
class ReversingProtector : DataProtector {
    var failOnUnprotect = false

    override fun protect(plain: ByteArray): ByteArray = plain.reversedArray()

    override fun unprotect(protectedData: ByteArray): ByteArray {
        if (failOnUnprotect) throw DataProtectionException("clave perdida")
        return protectedData.reversedArray()
    }
}

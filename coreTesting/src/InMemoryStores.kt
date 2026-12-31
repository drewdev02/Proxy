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
    /** Con ellos, el almacén falla como si el disco no respondiera. */
    var failOnGet = false
    var failOnPut = false
    var failOnRemove = false

    private val lock = SynchronizedObject()
    private val stored = mutableMapOf<String, String>()

    /** Copia de lo guardado ahora. */
    val values: Map<String, String> get() = synchronized(lock) { stored.toMap() }

    override fun getString(key: String): String? = synchronized(lock) {
        check(!failOnGet) { "almacén no disponible" }
        stored[key]
    }

    override fun putString(key: String, value: String) = synchronized(lock) {
        check(!failOnPut) { "almacén no disponible" }
        stored[key] = value
    }

    override fun remove(key: String) {
        check(!failOnRemove) { "almacén no disponible" }
        synchronized(lock) { stored.remove(key) }
    }
}

class InMemorySecretStore : SecretStore {
    val secrets = mutableMapOf<String, String>()
    var failOnPut = false
    var failOnGet = false
    var failOnRemove = false

    override fun put(key: String, value: String) {
        check(!failOnPut) { "almacén seguro no disponible" }
        secrets[key] = value
    }

    override fun get(key: String): String? {
        check(!failOnGet) { "almacén seguro no disponible" }
        return secrets[key]
    }

    override fun remove(key: String) {
        check(!failOnRemove) { "almacén seguro no disponible" }
        secrets.remove(key)
    }
}

/** Guarda lo que se registra. Se puede usar desde varios hilos a la vez. */
class RecordingLogger : Logger {
    private val lock = SynchronizedObject()
    private val recorded = mutableListOf<Pair<LogLevel, String>>()

    /** Lo registrado hasta ahora. */
    val entries: List<Pair<LogLevel, String>> get() = synchronized(lock) { recorded.toList() }

    override fun log(level: LogLevel, tag: String, message: String) {
        synchronized(lock) { recorded += level to message }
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

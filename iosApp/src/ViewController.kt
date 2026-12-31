package org.uci.proxy

import androidx.compose.ui.window.ComposeUIViewController
import org.uci.proxy.di.initKoin

// El nombre lo usa Swift (`ViewControllerKt.ViewController()`): no se puede pasar a camelCase.
@Suppress("ktlint:standard:function-naming")
fun ViewController() = ComposeUIViewController { App() }

/** Raíz de composición de iOS: la llama `iosApp.swift` una vez al arrancar. */
fun startKoinIos() {
    initKoin()
}

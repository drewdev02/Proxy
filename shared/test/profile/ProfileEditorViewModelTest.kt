package org.uci.proxy.profile

import kotlinx.coroutines.CompletableDeferred
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.profile.ProfileDraft
import org.uci.proxy.core.profile.ProfileField
import org.uci.proxy.core.profile.ProfileValidator
import org.uci.proxy.core.proxy.ProxyFailure
import org.uci.proxy.core.proxy.ProxyTestResult
import org.uci.proxy.fakes.FakeLocalNetworkPermission
import org.uci.proxy.fakes.FakeProfileRepository
import org.uci.proxy.fakes.FakeProxyTester
import org.uci.proxy.fakes.MainDispatcherTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileEditorViewModelTest : MainDispatcherTest() {
    private val uci = ProxyProfile("a1", "UCI", "proxy.uci.cu", 3128, ProxyProtocol.HTTP, "andrey")
    private val repository = FakeProfileRepository(listOf(uci)).apply { passwords[uci.id] = "secreta" }
    private val logger = RecordingLogger()

    private val proxyTester = FakeProxyTester()

    private val localNetwork = FakeLocalNetworkPermission()

    private fun newViewModel(tester: FakeProxyTester = proxyTester) =
        ProfileEditorViewModel(repository, ProfileValidator(), idGenerator = { "nuevo-id" }, tester, localNetwork, logger)

    private val validDraft = ProfileDraft("Casa", "10.0.0.1", "1080", ProxyProtocol.SOCKS5, "")

    @Test
    fun `starting without id shows an empty form for a new profile`() {
        val viewModel = newViewModel()

        viewModel.start(profileId = null)

        assertEquals(ProfileEditorUiState(isNew = true), viewModel.uiState.value)
    }

    @Test
    fun `starting with an id loads the profile and its password`() {
        val viewModel = newViewModel()

        viewModel.start(uci.id)

        val state = viewModel.uiState.value
        assertFalse(state.isNew)
        assertEquals(ProfileDraft("UCI", "proxy.uci.cu", "3128", ProxyProtocol.HTTP, "andrey"), state.draft)
        assertEquals("secreta", state.password)
    }

    @Test
    fun `starting again clears what the previous edit left`() {
        val viewModel = newViewModel()
        viewModel.start(uci.id)

        viewModel.start(profileId = null)

        assertEquals(ProfileEditorUiState(isNew = true), viewModel.uiState.value)
    }

    @Test
    fun `starting again for the same profile keeps what the user typed`() {
        // El sistema recrea la actividad al rotar el móvil y la pantalla vuelve a pedir el arranque.
        val viewModel = newViewModel()
        viewModel.start(uci.id)
        viewModel.updateDraft(validDraft)
        viewModel.updatePassword("clave")

        viewModel.start(uci.id)

        assertEquals(validDraft, viewModel.uiState.value.draft)
        assertEquals("clave", viewModel.uiState.value.password)
    }

    @Test
    fun `starting again for a new profile keeps the draft`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)

        viewModel.start(profileId = null)

        assertEquals(validDraft, viewModel.uiState.value.draft)
    }

    @Test
    fun `the uci quota follows the proxy until it is switched by hand`() {
        val viewModel = newViewModel()
        viewModel.start(uci.id)
        assertTrue(viewModel.uiState.value.checksUciQuota, "proxy.uci.cu: sí, sin tocar nada")

        viewModel.updateDraft(viewModel.uiState.value.draft.copy(host = "10.0.0.1"))
        assertFalse(viewModel.uiState.value.checksUciQuota)

        viewModel.setUciQuota(true)
        viewModel.save()

        assertEquals(true, repository.profiles.value.single { it.id == uci.id }.uciQuota)
    }

    @Test
    fun `saving a valid new profile stores it with a generated id`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)
        viewModel.updatePassword("clave")

        viewModel.save()

        val saved = ProxyProfile("nuevo-id", "Casa", "10.0.0.1", 1080, ProxyProtocol.SOCKS5, "")
        assertEquals(listOf(uci, saved), repository.profiles.value)
        assertEquals("clave", repository.passwords["nuevo-id"])
        assertTrue(viewModel.uiState.value.saved)
    }

    @Test
    fun `once the screen has handled the save the flag is cleared`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)
        viewModel.save()

        viewModel.savedHandled()

        // El view model se reutiliza: si la marca quedara puesta, el siguiente formulario se cerraría solo.
        assertFalse(viewModel.uiState.value.saved)
    }

    @Test
    fun `saving an edited profile keeps its id`() {
        val viewModel = newViewModel()
        viewModel.start(uci.id)
        viewModel.updateDraft(viewModel.uiState.value.draft.copy(port = "8080"))

        viewModel.save()

        assertEquals(listOf(uci.copy(port = 8080)), repository.profiles.value)
        assertEquals("secreta", repository.passwords[uci.id])
    }

    @Test
    fun `saving an invalid draft shows the errors and stores nothing`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft.copy(host = "http://proxy", port = "abc"))

        viewModel.save()

        val state = viewModel.uiState.value
        assertEquals(setOf(ProfileField.HOST, ProfileField.PORT), state.errors)
        assertFalse(state.saved)
        assertEquals(listOf(uci), repository.profiles.value)
    }

    @Test
    fun `editing a field clears only that field's error`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft.copy(host = "", port = "abc"))
        viewModel.save()

        viewModel.updateDraft(viewModel.uiState.value.draft.copy(host = "10.0.0.1"))

        assertEquals(setOf(ProfileField.PORT), viewModel.uiState.value.errors)
    }

    @Test
    fun `a storage failure is shown and logged instead of closing the form`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)
        repository.failWrites = true

        viewModel.save()

        val state = viewModel.uiState.value
        assertTrue(state.saveFailed)
        assertFalse(state.saved)
        assertFalse(state.isSaving)
        assertEquals(listOf(LogLevel.ERROR), logger.entries.map { it.first })
    }

    @Test
    fun `testing the proxy uses the form contents without saving anything`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)
        viewModel.updatePassword("clave")

        viewModel.testProxy()

        val (profile, password) = proxyTester.calls.single()
        assertEquals("10.0.0.1" to 1080, profile.host to profile.port)
        assertEquals("clave", password)
        assertEquals(ProxyTestUiState.Finished(ProxyTestResult.Success), viewModel.uiState.value.test)
        assertEquals(listOf(uci), repository.profiles.value)
    }

    @Test
    fun `a failed test shows the reason`() {
        proxyTester.result = ProxyTestResult.Failure(ProxyFailure.AuthRejected)
        val viewModel = newViewModel()
        viewModel.start(uci.id)

        viewModel.testProxy()

        assertEquals(
            ProxyTestUiState.Finished(ProxyTestResult.Failure(ProxyFailure.AuthRejected)),
            viewModel.uiState.value.test,
        )
    }

    @Test
    fun `without local network permission the proxy is not contacted`() {
        localNetwork.granted = false
        val viewModel = newViewModel()
        viewModel.start(uci.id)

        viewModel.testProxy()

        assertEquals(ProxyTestUiState.LocalNetworkDenied, viewModel.uiState.value.test)
        assertTrue(proxyTester.calls.isEmpty())
    }

    @Test
    fun `the permission is asked again on the next attempt`() {
        localNetwork.granted = false
        val viewModel = newViewModel()
        viewModel.start(uci.id)
        viewModel.testProxy()

        localNetwork.granted = true
        viewModel.testProxy()

        assertEquals(2, localNetwork.requests)
        assertEquals(ProxyTestUiState.Finished(ProxyTestResult.Success), viewModel.uiState.value.test)
    }

    @Test
    fun `testing an invalid form shows the errors and does not call the proxy`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft.copy(port = "abc"))

        viewModel.testProxy()

        assertEquals(setOf(ProfileField.PORT), viewModel.uiState.value.errors)
        assertTrue(proxyTester.calls.isEmpty())
        assertEquals(ProxyTestUiState.Idle, viewModel.uiState.value.test)
    }

    @Test
    fun `while a test runs the form is busy and a second test is ignored`() {
        val gate = CompletableDeferred<Unit>()
        val slowTester = FakeProxyTester(gate = gate)
        val viewModel = newViewModel(slowTester)
        viewModel.start(uci.id)

        viewModel.testProxy()
        viewModel.testProxy()

        assertEquals(ProxyTestUiState.Running, viewModel.uiState.value.test)
        assertTrue(viewModel.uiState.value.isBusy)
        assertEquals(1, slowTester.calls.size)

        gate.complete(Unit)

        assertEquals(ProxyTestUiState.Finished(ProxyTestResult.Success), viewModel.uiState.value.test)
        assertFalse(viewModel.uiState.value.isBusy)
    }

    @Test
    fun `editing the form discards the previous test result`() {
        val viewModel = newViewModel()
        viewModel.start(uci.id)
        viewModel.testProxy()

        viewModel.updatePassword("otra")

        assertEquals(ProxyTestUiState.Idle, viewModel.uiState.value.test)
    }

    @Test
    fun `changing the form after a failure hides the failure message`() {
        val viewModel = newViewModel()
        viewModel.start(profileId = null)
        viewModel.updateDraft(validDraft)
        repository.failWrites = true
        viewModel.save()

        viewModel.updatePassword("otra")

        assertFalse(viewModel.uiState.value.saveFailed)
    }
}

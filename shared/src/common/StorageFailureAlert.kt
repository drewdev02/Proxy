package org.uci.proxy.common

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.ui.components.UciInlineAlert
import org.uci.proxy.ui.components.UciTone

/**
 * El aviso de que no se pudo guardar o borrar: con un texto propio si falló el almacén seguro del sistema
 * ([StorageFailure.SECURE_STORAGE]), que la persona puede tener que arreglar en sus ajustes, y uno general si no.
 */
@Composable
internal fun StorageFailureAlert(
    failure: StorageFailure?,
    title: StringResource,
    secureStorageMessage: StringResource,
    otherMessage: StringResource,
    onDismiss: (() -> Unit)? = null,
) {
    UciInlineAlert(
        stringResource(if (failure == StorageFailure.SECURE_STORAGE) secureStorageMessage else otherMessage),
        title = stringResource(title),
        tone = UciTone.Danger,
        onDismiss = onDismiss,
    )
}

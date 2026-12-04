@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.activity.compose
import androidx.compose.runtime.Composable
fun androidx.activity.ComponentActivity.setContent(parent: androidx.compose.runtime.CompositionContext? = null, content: @Composable () -> Unit) {}
@Composable fun <I, O> rememberLauncherForActivityResult(contract: androidx.activity.result.contract.ActivityResultContract<I, O>, onResult: (O) -> Unit): androidx.activity.result.ActivityResultLauncher<I> = TODO()

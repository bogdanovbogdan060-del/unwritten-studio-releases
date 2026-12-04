@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.activity
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
open class ComponentActivity : android.app.Activity() {
    fun <I, O> registerForActivityResult(contract: ActivityResultContract<I, O>, callback: ActivityResultCallback<O>): ActivityResultLauncher<I> = TODO()
}
class SystemBarStyle private constructor() {
    companion object {
        fun dark(scrim: Int): SystemBarStyle = TODO()
        fun light(scrim: Int, darkScrim: Int): SystemBarStyle = TODO()
        fun auto(lightScrim: Int, darkScrim: Int): SystemBarStyle = TODO()
    }
}
fun ComponentActivity.enableEdgeToEdge(statusBarStyle: SystemBarStyle = TODO(), navigationBarStyle: SystemBarStyle = TODO()) {}

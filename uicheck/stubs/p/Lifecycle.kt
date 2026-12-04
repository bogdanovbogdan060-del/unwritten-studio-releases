@file:Suppress("unused")
package androidx.lifecycle
abstract class Lifecycle { enum class State { DESTROYED, INITIALIZED, CREATED, STARTED, RESUMED }; abstract val currentState: State }
interface LifecycleOwner { val lifecycle: Lifecycle }
class ViewModelStore
interface ViewModelStoreOwner { val viewModelStore: ViewModelStore }
class ViewModelProvider { interface Factory }
interface HasDefaultViewModelProviderFactory { val defaultViewModelProviderFactory: ViewModelProvider.Factory; val defaultViewModelCreationExtras: androidx.lifecycle.viewmodel.CreationExtras }

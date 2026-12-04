@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.activity.result
fun interface ActivityResultCallback<O> { fun onActivityResult(result: O) }
abstract class ActivityResultLauncher<I> { abstract fun launch(input: I) }
class PickVisualMediaRequest
fun PickVisualMediaRequest(mediaType: androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.VisualMediaType = androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo): PickVisualMediaRequest = PickVisualMediaRequest()

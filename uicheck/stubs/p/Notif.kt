@file:Suppress("unused", "UNUSED_PARAMETER")
package androidx.core.app
object NotificationCompat { class Builder(c: android.content.Context, channel: String) {
    fun setSmallIcon(i: Int) = this; fun setContentTitle(t: CharSequence?) = this; fun setContentText(t: CharSequence?) = this
    fun setOngoing(b: Boolean) = this; fun setOnlyAlertOnce(b: Boolean) = this; fun build(): android.app.Notification = TODO() } }

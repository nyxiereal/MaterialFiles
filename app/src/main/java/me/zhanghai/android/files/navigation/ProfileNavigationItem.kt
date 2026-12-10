package me.zhanghai.android.files.navigation

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserHandle
import me.zhanghai.android.files.R

/** Android's forwarder checks cross-profile policy and carries the result back to the caller. */
internal fun profileNavigationItems(activity: Activity): List<NavigationItem> {
    val manager = activity.packageManager
    val caller = activity.callingPackage
    if (caller != null &&
        (manager.checkPermission("android.permission.INTERACT_ACROSS_USERS", caller)
            == PackageManager.PERMISSION_GRANTED ||
            manager.checkPermission("android.permission.INTERACT_ACROSS_USERS_FULL", caller)
            == PackageManager.PERMISSION_GRANTED)) {
        @Suppress("DEPRECATION")
        val excluded = activity.intent.getParcelableArrayListExtra<UserHandle>(
            "android.provider.extra.EXCLUDED_USERS"
        )
        if (!excluded.isNullOrEmpty()) return emptyList()
    }
    val request = Intent(activity.intent).setComponent(null).setPackage(null)
    return manager.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY)
        .filter { it.activityInfo.packageName == "android" && it.activityInfo.name in FORWARDERS }
        .map { resolved ->
            val component = ComponentName(resolved.activityInfo.packageName, resolved.activityInfo.name)
            val intent = Intent(request).setComponent(component).apply {
                removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            }
            ProfileNavigationItem(component, resolved.loadLabel(manager).toString(), intent)
        }
}

private val FORWARDERS = setOf(
    "com.android.internal.app.ForwardIntentToParent",
    "com.android.internal.app.ForwardIntentToManagedProfile"
)

private class ProfileNavigationItem(
    component: ComponentName,
    private val title: String,
    private val intent: Intent
) : NavigationItem() {
    override val id: Long = component.flattenToString().hashCode().toLong()
    override val iconRes: Int = R.drawable.directory_icon_white_24dp

    override fun getTitle(context: Context): String = title

    override fun onClick(listener: Listener) = listener.launchIntent(Intent(intent))
}

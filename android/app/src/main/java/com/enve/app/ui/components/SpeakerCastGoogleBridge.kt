package com.enve.app.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.mediarouter.app.MediaRouteButton
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteControllerDialog
import com.enve.app.R
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

private const val CAST_BRIDGE_TAG = "CastButton"

internal fun isGooglePlayServicesAvailable(activity: Activity): Boolean =
    runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity) ==
            ConnectionResult.SUCCESS
    }.getOrDefault(false)

internal fun unwrapActivity(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal class GoogleCastBridgeHandle {
    private var button: SafeMediaRouteButton? = null

    internal fun attach(view: SafeMediaRouteButton) {
        button = view
    }

    internal fun detach(view: SafeMediaRouteButton?) {
        if (view == null || button === view) {
            button = null
        }
    }

    fun openNativeChooser(): Boolean = button?.performClick() == true
}

@Composable
internal fun GoogleCastBridgeHost(
    activity: Activity,
    handle: GoogleCastBridgeHandle,
) {
    val currentHandle by rememberUpdatedState(handle)
    DisposableEffect(activity, handle) {
        onDispose {
            currentHandle.detach(null)
        }
    }

    AndroidView(
        modifier = Modifier
            .size(0.dp)
            .clearAndSetSemantics {},
        factory = {
            val themedCtx = ContextThemeWrapper(activity, R.style.Theme_EnveCast)
            val button = SafeMediaRouteButton(themedCtx, activity as? FragmentActivity).apply {
                alpha = 0f
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            runCatching {
                CastButtonFactory.setUpMediaRouteButton(themedCtx, button)
            }.onFailure { error ->
                Log.w(CAST_BRIDGE_TAG, "MediaRouteButton setup failed", error)
            }
            currentHandle.attach(button)
            button
        },
        update = { button ->
            currentHandle.attach(button)
        },
        onRelease = { button ->
            currentHandle.detach(button)
        },
    )
}

@SuppressLint("ViewConstructor")
internal class SafeMediaRouteButton(
    context: Context,
    private val fragmentActivity: FragmentActivity?,
) : MediaRouteButton(context) {
    override fun performClick(): Boolean {
        val openedNativePicker = if (fragmentActivity != null) {
            runCatching {
                super.performClick()
            }.getOrElse { error ->
                Log.w(CAST_BRIDGE_TAG, "MediaRoute built-in chooser failed; using fallback", error)
                false
            }
        } else {
            false
        }
        if (openedNativePicker) {
            return true
        }

        return runCatching {
            showFallbackRouteDialog()
        }.getOrElse { error ->
            Log.w(CAST_BRIDGE_TAG, "Failed to show cast fallback dialog", error)
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun showFallbackRouteDialog(): Boolean {
        val themedContext = ContextThemeWrapper(context, R.style.Theme_EnveCastDialog)
        val connected = runCatching {
            CastContext.getSharedInstance()?.sessionManager?.currentCastSession?.isConnected == true
        }.getOrDefault(false)
        val dialog = if (connected) {
            MediaRouteControllerDialog(themedContext, androidx.appcompat.R.style.Theme_AppCompat_Dialog)
        } else {
            MediaRouteChooserDialog(themedContext, androidx.appcompat.R.style.Theme_AppCompat_Dialog)
                .apply { routeSelector = this@SafeMediaRouteButton.routeSelector }
        }
        dialog.show()
        return true
    }
}

package com.drdisagree.teledrive.ios.ui

import platform.UIKit.UIApplication
import platform.UIKit.UINavigationController
import platform.UIKit.popoverPresentationController
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UITabBarController
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

/** The view controller sheets and pickers present from: the frontmost one in the active scene. */
internal object IosPresenter {

    fun top(): UIViewController? {
        val window = keyWindow() ?: return null
        var current = window.rootViewController ?: return null
        while (true) {
            current = when {
                current.presentedViewController != null -> current.presentedViewController!!
                current is UINavigationController && current.visibleViewController != null ->
                    current.visibleViewController!!

                current is UITabBarController && current.selectedViewController != null ->
                    current.selectedViewController!!

                else -> return current
            }
        }
    }

    fun present(controller: UIViewController) {
        val presenter = top() ?: return
        // iPad shows sheets as popovers, which need an anchor.
        controller.popoverPresentationController?.let { popover ->
            popover.sourceView = presenter.view
            popover.sourceRect = presenter.view.bounds
            popover.permittedArrowDirections = 0u
        }
        presenter.presentViewController(controller, animated = true, completion = null)
    }

    private fun keyWindow(): UIWindow? {
        val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
        val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
            ?: scenes.firstOrNull()
        val windows = scene?.windows?.filterIsInstance<UIWindow>().orEmpty()
        return windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
    }
}

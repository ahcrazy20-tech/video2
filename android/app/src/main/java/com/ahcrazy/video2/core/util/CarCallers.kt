package com.ahcrazy.video2.core.util

/**
 * Which apps may browse and play the library through [com.ahcrazy.video2.ui.player.CarMediaService]. The service has to be exported
 * for Android Auto, the car's Bluetooth, the Assistant and the system media controls, but it used to hand the whole library (titles,
 * thumbnails, any file the caller named) to ANY app that bound to it. Package names come from the system, an app cannot choose its own.
 */
object CarCallers {
    /** The car, the Assistant and the system's own media UI. System apps and trusted controllers are accepted on top of this list. */
    private val known = setOf(
        "com.google.android.projection.gearhead", // Android Auto
        "com.google.android.googlequicksearchbox", // Google Assistant
        "com.google.android.carassistant",
        "com.google.android.apps.automotive.templates.host",
        "com.android.systemui",
        "com.android.bluetooth", // the car's Bluetooth media browsing
        "com.android.car.media",
    )

    fun allowed(callerPackage: String, ownPackage: String): Boolean = callerPackage == ownPackage || callerPackage in known
}

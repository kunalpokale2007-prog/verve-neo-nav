package com.verveneo.navbridge

enum class ManeuverType {
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    U_TURN_LEFT,
    U_TURN_RIGHT,
    ROUNDABOUT,
    ARRIVE
}

data class NavState(
    val maneuver: ManeuverType = ManeuverType.RIGHT,
    val instruction: String = "Turn right",
    val distanceMeters: Int = 250,
    val roadName: String = "MG Road",
    val remainingKm: Double = 4.2,
    val eta: String = "--:--"
)

data class HudPrefs(
    val nightTheme: Boolean = true,
    val glanceMode: Boolean = false,
    val useMph: Boolean = false,
    val clockZone: String = "none",
    val vibrateOnTurn: Boolean = true,
    val vibrateDistanceMeters: Int = 150,
    val minCooldownMs: Long = 15000L
)

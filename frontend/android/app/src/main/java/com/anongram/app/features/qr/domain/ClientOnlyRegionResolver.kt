package com.anongram.app.features.qr.domain

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import com.anongram.app.core.permissions.PermissionUtils
import java.util.Locale
import java.util.TimeZone

/**
 * Локальный определитель города и страны для любой страны мира строго на стороне устройства:
 * - НИКОГДА не отправляет координаты, часовой пояс или страну на сервер;
 * - Не привязан к одному городу/стране (работает для КР, Казахстана, РФ, ЕС, США, Азии и др.).
 */
object ClientOnlyRegionResolver {

    data class ClientRegion(
        val label: String,
        val lat: Double,
        val lon: Double,
        val isFromGps: Boolean
    )

    private val timezoneCoords: Map<String, Pair<Double, Double>> = mapOf(
        "asia/bishkek" to (42.8746 to 74.5698),
        "asia/almaty" to (43.2389 to 76.8897),
        "asia/qyzylorda" to (44.8488 to 65.4823),
        "asia/tashkent" to (41.2995 to 69.2401),
        "asia/dushanbe" to (38.5598 to 68.7870),
        "asia/ashgabat" to (37.9601 to 58.3261),
        "asia/baku" to (40.4093 to 49.8671),
        "asia/tbilisi" to (41.7151 to 44.8271),
        "asia/yerevan" to (40.1792 to 44.4991),
        "europe/moscow" to (55.7558 to 37.6173),
        "europe/minsk" to (53.9006 to 27.5590),
        "europe/kyiv" to (50.4501 to 30.5234),
        "europe/kiev" to (50.4501 to 30.5234),
        "europe/istanbul" to (41.0082 to 28.9784),
        "asia/dubai" to (25.2048 to 55.2708),
        "europe/berlin" to (52.5200 to 13.4050),
        "europe/paris" to (48.8566 to 2.3522),
        "europe/london" to (51.5072 to -0.1276),
        "europe/zurich" to (47.3769 to 8.5417),
        "europe/warsaw" to (52.2297 to 21.0122),
        "europe/prague" to (50.0755 to 14.4378),
        "europe/amsterdam" to (52.3676 to 4.9041),
        "europe/madrid" to (40.4168 to -3.7038),
        "europe/rome" to (41.9028 to 12.4964),
        "america/new_york" to (40.7128 to -74.0060),
        "america/chicago" to (41.8781 to -87.6298),
        "america/los_angeles" to (34.0522 to -118.2437),
        "america/toronto" to (43.6532 to -79.3832),
        "asia/tokyo" to (35.6762 to 139.6503),
        "asia/seoul" to (37.5665 to 126.9780),
        "asia/singapore" to (1.3521 to 103.8198),
        "asia/bangkok" to (13.7563 to 100.5018),
        "asia/kolkata" to (28.6139 to 77.2090),
        "australia/sydney" to (-33.8688 to 151.2093)
    )

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun resolveLocalOnlyRegion(context: Context): ClientRegion {
        val appCtx = context.applicationContext
        val locale = Locale.getDefault()

        // 1. При наличии разрешения на геолокацию берём реальные координаты устройства и локальный Geocoder
        if (PermissionUtils.hasLocationPermission(appCtx)) {
            val loc = getBestLastKnownLocation(appCtx)
            if (loc != null) {
                val geoLabel = runCatching {
                    val addresses = Geocoder(appCtx, locale).getFromLocation(loc.latitude, loc.longitude, 1)
                    val addr = addresses?.firstOrNull()
                    val city = addr?.locality ?: addr?.subAdminArea ?: addr?.adminArea
                    val country = addr?.countryName
                    listOfNotNull(city?.takeIf { it.isNotBlank() }, country?.takeIf { it.isNotBlank() })
                        .joinToString(", ")
                }.getOrNull().orEmpty()

                if (geoLabel.isNotBlank()) {
                    return ClientRegion(
                        label = geoLabel,
                        lat = loc.latitude,
                        lon = loc.longitude,
                        isFromGps = true
                    )
                }
            }
        }

        // 2. Фолбэк для любой страны мира по локальному TimeZone + Locale устройства
        return resolveFromTimezoneAndLocale(TimeZone.getDefault().id, locale)
    }

    internal fun resolveFromTimezoneAndLocale(tzIdRaw: String, locale: Locale): ClientRegion {
        val tzId = tzIdRaw.trim()
        val tzLower = tzId.lowercase(Locale.ROOT)
        val cityFromTz = tzId.substringAfterLast('/')
            .replace('_', ' ')
            .trim()
            .takeIf { it.isNotBlank() && !it.equals("UTC", true) && !it.equals("GMT", true) }

        val countryName = locale.displayCountry.trim().takeIf { it.isNotBlank() }
        val coords = timezoneCoords[tzLower] ?: (0.0 to 0.0)

        val label = listOfNotNull(cityFromTz, countryName)
            .distinct()
            .joinToString(", ")
            .ifBlank { tzId.ifBlank { "Local Device" } }

        return ClientRegion(
            label = label,
            lat = coords.first,
            lon = coords.second,
            isFromGps = false
        )
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(context: Context): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var best: Location? = null
        for (p in providers) {
            val cand = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || cand.time > best.time) {
                best = cand
            }
        }
        return best
    }
}

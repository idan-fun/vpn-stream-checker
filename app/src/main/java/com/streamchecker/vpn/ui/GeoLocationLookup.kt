package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import kotlin.math.cos
import kotlin.math.sin

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

enum class MapPinStatus {
    QUEUED,
    TESTING,
    WORKING,
    FAILED
}

data class WorldMapPin(
    val id: String,
    val label: String,
    val shortLabel: String,
    val latitude: Double,
    val longitude: Double,
    val status: MapPinStatus
)

/**
 * Pure JVM helper that resolves geographic coordinates (lat/lon) for VPN servers and maps
 * runner snapshots or selected server lists to color-coded WorldMapPin items.
 */
object GeoLocationLookup {

    fun resolveCoordinates(server: VpnServer?, fallbackLocationText: String = ""): GeoPoint {
        if (server != null) {
            val lat = server.latitude
            val lon = server.longitude
            if (lat != null && lon != null &&
                lat.isFinite() && lon.isFinite() &&
                lat in -85.0..85.0 && lon in -180.0..180.0 &&
                !(lat == 0.0 && lon == 0.0)
            ) {
                return GeoPoint(lat, lon)
            }

            // 1. City exact or substring match
            val cityKey = normalize(server.city)
            if (cityKey.isNotEmpty()) {
                CITY_COORDS[cityKey]?.let { return it }
            }

            // 2. ISO-2 country code match
            val cc = server.countryCode.trim().uppercase()
            if (cc.isNotEmpty()) {
                COUNTRY_CODE_COORDS[cc]?.let { return it }
            }

            // 3. Country name match
            val countryKey = normalize(server.country)
            if (countryKey.isNotEmpty()) {
                COUNTRY_NAME_COORDS[countryKey]?.let { return it }
            }
        }

        // 4. Fallback parsing from free-form location string ("Germany — Frankfurt" or "US")
        if (fallbackLocationText.isNotBlank()) {
            val parts = fallbackLocationText.split("—", "-", ",", "(", ")")
                .map { normalize(it) }
                .filter { it.isNotEmpty() }
            for (part in parts) {
                CITY_COORDS[part]?.let { return it }
            }
            for (part in parts) {
                COUNTRY_NAME_COORDS[part]?.let { return it }
                if (part.length == 2) {
                    COUNTRY_CODE_COORDS[part.uppercase()]?.let { return it }
                }
            }
        }

        // 5. Region fallback
        val region = server?.region?.lowercase().orEmpty()
        return when {
            region.contains("europe") -> GeoPoint(50.1, 10.2)
            region.contains("america") -> GeoPoint(39.0, -96.0)
            region.contains("asia") -> GeoPoint(22.0, 114.0)
            region.contains("middle east") -> GeoPoint(29.0, 42.0)
            region.contains("africa") -> GeoPoint(-1.3, 22.0)
            else -> GeoPoint(25.0, 10.0)
        }
    }

    fun toMapPinStatus(status: TestStatus): MapPinStatus = when (status) {
        TestStatus.PASS -> MapPinStatus.WORKING
        TestStatus.CONNECTING_VPN, TestStatus.TESTING_STREAM -> MapPinStatus.TESTING
        TestStatus.PENDING -> MapPinStatus.QUEUED
        TestStatus.PLAYLIST_ONLY_OK, TestStatus.FAIL, TestStatus.VPN_ERROR, TestStatus.SKIPPED -> MapPinStatus.FAILED
    }

    fun buildPinsFromResults(results: List<LocationTestResult>): List<WorldMapPin> {
        val raw = results.map { res ->
            val pt = resolveCoordinates(res.server, res.location)
            val label = res.server?.displayName() ?: res.location
            val shortLabel = buildShortLabel(res.server, label)
            WorldMapPin(
                id = res.server?.id ?: res.location,
                label = label,
                shortLabel = shortLabel,
                latitude = pt.latitude,
                longitude = pt.longitude,
                status = toMapPinStatus(res.status)
            )
        }
        return spreadOverlappingPins(raw)
    }

    fun buildQueuedPinsFromServers(servers: List<VpnServer>): List<WorldMapPin> {
        val raw = servers.map { server ->
            val pt = resolveCoordinates(server, server.displayName())
            WorldMapPin(
                id = server.id,
                label = server.displayName(),
                shortLabel = buildShortLabel(server, server.displayName()),
                latitude = pt.latitude,
                longitude = pt.longitude,
                status = MapPinStatus.QUEUED
            )
        }
        return spreadOverlappingPins(raw)
    }

    private fun buildShortLabel(server: VpnServer?, fallback: String): String {
        if (server == null) return fallback.take(18)
        val cc = server.countryCode.trim().uppercase()
        return when {
            server.city.isNotBlank() && cc.isNotBlank() -> "$cc ${server.city}".take(20)
            server.city.isNotBlank() -> server.city.take(20)
            server.country.isNotBlank() -> server.country.take(20)
            else -> fallback.take(18)
        }
    }

    /**
     * Converts an ISO-2 country code (e.g. "DE", "US", "UK"->"GB") to a Unicode flag emoji.
     */
    fun countryCodeToFlagEmoji(countryCode: String?): String {
        val raw = countryCode?.trim()?.uppercase().orEmpty()
        val normalized = if (raw == "UK") "GB" else raw
        if (normalized.length != 2 || normalized[0] !in 'A'..'Z' || normalized[1] !in 'A'..'Z') {
            return "\uD83C\uDF10" // globe fallback
        }
        val first = 0x1F1E6 + (normalized[0] - 'A')
        val second = 0x1F1E6 + (normalized[1] - 'A')
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    fun resolveCountryFlag(server: VpnServer?, fallbackLocationText: String = ""): String {
        val directCode = server?.countryCode?.trim().orEmpty()
        if (directCode.length == 2) return countryCodeToFlagEmoji(directCode)

        val countryName = server?.country?.let { normalize(it) }.orEmpty()
        if (countryName.isNotEmpty()) {
            COUNTRY_NAME_TO_CODE[countryName]?.let { return countryCodeToFlagEmoji(it) }
        }

        if (fallbackLocationText.isNotBlank()) {
            val parts = fallbackLocationText.split("—", "-", ",", "(", ")")
                .map { normalize(it) }
                .filter { it.isNotEmpty() }
            for (part in parts) {
                COUNTRY_NAME_TO_CODE[part]?.let { return countryCodeToFlagEmoji(it) }
                if (part.length == 2 && COUNTRY_CODE_COORDS.containsKey(part.uppercase())) {
                    return countryCodeToFlagEmoji(part)
                }
            }
        }
        return "\uD83C\uDF10"
    }

    /**
     * Returns only the city name (falling back to country/label only when city is empty)
     * for clean, compact TV flag + city rows.
     */
    fun resolveCityLabel(server: VpnServer?, fallbackLocationText: String = ""): String {
        if (server != null) {
            if (server.city.isNotBlank()) return server.city.trim()
            if (server.country.isNotBlank()) return server.country.trim()
        }
        val text = fallbackLocationText.trim()
        if (text.contains("—")) {
            val right = text.substringAfterLast("—").trim()
            if (right.isNotEmpty()) return right
        }
        return text.ifBlank { "Location" }
    }

    fun formatFlagAndCity(server: VpnServer?, fallbackLocationText: String = ""): String {
        val flag = resolveCountryFlag(server, fallbackLocationText)
        val city = resolveCityLabel(server, fallbackLocationText)
        return "$flag $city"
    }

    /**
     * Applies a tiny deterministic spiral offset when multiple servers resolve to identical
     * country-centroid coordinates so pins stay visually distinct on the map.
     */
    private fun spreadOverlappingPins(pins: List<WorldMapPin>): List<WorldMapPin> {
        val counts = HashMap<String, Int>()
        return pins.map { pin ->
            val bucket = "${(pin.latitude * 2).toInt()}_${(pin.longitude * 2).toInt()}"
            val idx = counts.getOrDefault(bucket, 0)
            counts[bucket] = idx + 1
            if (idx == 0) {
                pin
            } else {
                val angle = idx * 2.399963 // golden angle in radians
                val radiusDeg = (1.1 + (idx * 0.25)).coerceAtMost(3.5)
                pin.copy(
                    latitude = (pin.latitude + sin(angle) * radiusDeg * 0.65).coerceIn(-78.0, 82.0),
                    longitude = (pin.longitude + cos(angle) * radiusDeg).coerceIn(-178.0, 178.0)
                )
            }
        }
    }

    private fun normalize(value: String): String =
        value.trim().lowercase().replace(Regex("\\s+"), " ")

    private val CITY_COORDS: Map<String, GeoPoint> = mapOf(
        // North America
        "new york" to GeoPoint(40.71, -74.01),
        "new york city" to GeoPoint(40.71, -74.01),
        "latham" to GeoPoint(42.75, -73.76),
        "boston" to GeoPoint(42.36, -71.06),
        "buffalo" to GeoPoint(42.89, -78.88),
        "ashburn" to GeoPoint(39.04, -77.49),
        "washington" to GeoPoint(38.91, -77.04),
        "charlotte" to GeoPoint(35.23, -80.84),
        "atlanta" to GeoPoint(33.75, -84.39),
        "miami" to GeoPoint(25.76, -80.19),
        "tampa" to GeoPoint(27.95, -82.46),
        "chicago" to GeoPoint(41.88, -87.63),
        "detroit" to GeoPoint(42.33, -83.05),
        "dallas" to GeoPoint(32.78, -96.80),
        "houston" to GeoPoint(29.76, -95.37),
        "kansas city" to GeoPoint(39.10, -94.58),
        "st. louis" to GeoPoint(38.63, -90.20),
        "denver" to GeoPoint(39.74, -104.99),
        "salt lake city" to GeoPoint(40.76, -111.89),
        "phoenix" to GeoPoint(33.45, -112.07),
        "las vegas" to GeoPoint(36.17, -115.14),
        "los angeles" to GeoPoint(34.05, -118.24),
        "san francisco" to GeoPoint(37.77, -122.42),
        "san jose" to GeoPoint(37.34, -121.89),
        "bend" to GeoPoint(44.06, -121.31),
        "seattle" to GeoPoint(47.61, -122.33),
        "toronto" to GeoPoint(43.65, -79.38),
        "montreal" to GeoPoint(45.50, -73.57),
        "vancouver" to GeoPoint(49.28, -123.12),
        "calgary" to GeoPoint(51.05, -114.07),
        "mexico city" to GeoPoint(19.43, -99.13),
        // South America
        "sao paulo" to GeoPoint(-23.55, -46.63),
        "são paulo" to GeoPoint(-23.55, -46.63),
        "rio de janeiro" to GeoPoint(-22.91, -43.17),
        "buenos aires" to GeoPoint(-34.60, -58.38),
        "santiago" to GeoPoint(-33.45, -70.67),
        "bogota" to GeoPoint(4.71, -74.07),
        "bogotá" to GeoPoint(4.71, -74.07),
        "lima" to GeoPoint(-12.05, -77.04),
        // Europe
        "london" to GeoPoint(51.51, -0.13),
        "manchester" to GeoPoint(53.48, -2.24),
        "glasgow" to GeoPoint(55.86, -4.25),
        "edinburgh" to GeoPoint(55.95, -3.19),
        "dublin" to GeoPoint(53.35, -6.26),
        "amsterdam" to GeoPoint(52.37, 4.90),
        "brussels" to GeoPoint(50.85, 4.35),
        "paris" to GeoPoint(48.86, 2.35),
        "marseille" to GeoPoint(43.30, 5.37),
        "bordeaux" to GeoPoint(44.84, -0.58),
        "frankfurt" to GeoPoint(50.11, 8.68),
        "berlin" to GeoPoint(52.52, 13.40),
        "munich" to GeoPoint(48.14, 11.58),
        "dusseldorf" to GeoPoint(51.23, 6.77),
        "zurich" to GeoPoint(47.37, 8.54),
        "vienna" to GeoPoint(48.21, 16.37),
        "madrid" to GeoPoint(40.42, -3.70),
        "barcelona" to GeoPoint(41.39, 2.17),
        "valencia" to GeoPoint(39.47, -0.38),
        "lisbon" to GeoPoint(38.72, -9.14),
        "porto" to GeoPoint(41.16, -8.63),
        "milan" to GeoPoint(45.46, 9.19),
        "rome" to GeoPoint(41.90, 12.50),
        "palermo" to GeoPoint(38.12, 13.36),
        "prague" to GeoPoint(50.08, 14.44),
        "warsaw" to GeoPoint(52.23, 21.01),
        "gdansk" to GeoPoint(54.35, 18.65),
        "budapest" to GeoPoint(47.50, 19.04),
        "bucharest" to GeoPoint(44.43, 26.10),
        "sofia" to GeoPoint(42.70, 23.32),
        "athens" to GeoPoint(37.98, 23.73),
        "stockholm" to GeoPoint(59.33, 18.07),
        "gothenburg" to GeoPoint(57.71, 11.97),
        "malmo" to GeoPoint(55.60, 13.00),
        "oslo" to GeoPoint(59.91, 10.75),
        "copenhagen" to GeoPoint(55.68, 12.57),
        "helsinki" to GeoPoint(60.17, 24.94),
        "reykjavik" to GeoPoint(64.15, -21.94),
        "tallinn" to GeoPoint(59.44, 24.75),
        "riga" to GeoPoint(56.95, 24.11),
        "vilnius" to GeoPoint(54.69, 25.28),
        "kyiv" to GeoPoint(50.45, 30.52),
        "belgrade" to GeoPoint(44.79, 20.45),
        "zagreb" to GeoPoint(45.81, 15.98),
        "ljubljana" to GeoPoint(46.06, 14.51),
        "bratislava" to GeoPoint(48.15, 17.11),
        "tirana" to GeoPoint(41.33, 19.82),
        "nicosia" to GeoPoint(35.19, 33.38),
        // Middle East & Africa
        "istanbul" to GeoPoint(41.01, 28.98),
        "tel aviv" to GeoPoint(32.08, 34.78),
        "jerusalem" to GeoPoint(31.77, 35.21),
        "dubai" to GeoPoint(25.20, 55.27),
        "tbilisi" to GeoPoint(41.72, 44.83),
        "cairo" to GeoPoint(30.04, 31.24),
        "johannesburg" to GeoPoint(-26.20, 28.05),
        "cape town" to GeoPoint(-33.92, 18.42),
        "lagos" to GeoPoint(6.52, 3.38),
        "algiers" to GeoPoint(36.75, 3.06),
        "casablanca" to GeoPoint(33.57, -7.59),
        // Asia Pacific
        "tokyo" to GeoPoint(35.68, 139.69),
        "osaka" to GeoPoint(34.69, 135.50),
        "seoul" to GeoPoint(37.57, 126.98),
        "taipei" to GeoPoint(25.03, 121.57),
        "hong kong" to GeoPoint(22.32, 114.17),
        "singapore" to GeoPoint(1.35, 103.82),
        "kuala lumpur" to GeoPoint(3.14, 101.69),
        "bangkok" to GeoPoint(13.76, 100.50),
        "ho chi minh city" to GeoPoint(10.82, 106.63),
        "hanoi" to GeoPoint(21.03, 105.85),
        "manila" to GeoPoint(14.60, 120.98),
        "jakarta" to GeoPoint(-6.21, 106.85),
        "mumbai" to GeoPoint(19.08, 72.88),
        "chennai" to GeoPoint(13.08, 80.27),
        "new delhi" to GeoPoint(28.61, 77.21),
        "dhaka" to GeoPoint(23.81, 90.41),
        "sydney" to GeoPoint(-33.87, 151.21),
        "melbourne" to GeoPoint(-37.81, 144.96),
        "brisbane" to GeoPoint(-27.47, 153.03),
        "perth" to GeoPoint(-31.95, 115.86),
        "adelaide" to GeoPoint(-34.93, 138.60),
        "auckland" to GeoPoint(-36.85, 174.76)
    )

    private val COUNTRY_CODE_COORDS: Map<String, GeoPoint> = mapOf(
        "US" to GeoPoint(39.5, -98.3),
        "CA" to GeoPoint(56.1, -106.3),
        "MX" to GeoPoint(23.6, -102.5),
        "BR" to GeoPoint(-14.2, -51.9),
        "AR" to GeoPoint(-34.6, -63.6),
        "CL" to GeoPoint(-33.4, -70.6),
        "CO" to GeoPoint(4.6, -74.1),
        "PE" to GeoPoint(-9.2, -75.0),
        "CR" to GeoPoint(9.9, -84.1),
        "PA" to GeoPoint(9.0, -79.5),
        "EC" to GeoPoint(-1.8, -78.2),
        "UY" to GeoPoint(-32.5, -55.8),
        "VE" to GeoPoint(6.4, -66.6),
        "BO" to GeoPoint(-16.3, -63.6),
        "PR" to GeoPoint(18.2, -66.6),
        "GB" to GeoPoint(54.0, -2.0),
        "UK" to GeoPoint(54.0, -2.0),
        "IE" to GeoPoint(53.4, -8.2),
        "FR" to GeoPoint(46.2, 2.2),
        "DE" to GeoPoint(51.2, 10.4),
        "NL" to GeoPoint(52.1, 5.3),
        "BE" to GeoPoint(50.5, 4.5),
        "LU" to GeoPoint(49.8, 6.1),
        "CH" to GeoPoint(46.8, 8.2),
        "LI" to GeoPoint(47.2, 9.5),
        "AT" to GeoPoint(47.5, 14.6),
        "ES" to GeoPoint(40.5, -3.7),
        "PT" to GeoPoint(39.4, -8.2),
        "AD" to GeoPoint(42.5, 1.5),
        "IT" to GeoPoint(41.9, 12.6),
        "MT" to GeoPoint(35.9, 14.4),
        "DK" to GeoPoint(56.3, 9.5),
        "NO" to GeoPoint(60.5, 8.5),
        "SE" to GeoPoint(60.1, 18.6),
        "FI" to GeoPoint(61.9, 25.7),
        "IS" to GeoPoint(64.9, -19.0),
        "PL" to GeoPoint(51.9, 19.1),
        "CZ" to GeoPoint(49.8, 15.5),
        "SK" to GeoPoint(48.7, 19.7),
        "HU" to GeoPoint(47.2, 19.5),
        "RO" to GeoPoint(45.9, 25.0),
        "BG" to GeoPoint(42.7, 25.5),
        "GR" to GeoPoint(39.1, 21.8),
        "CY" to GeoPoint(35.1, 33.4),
        "HR" to GeoPoint(45.1, 15.2),
        "SI" to GeoPoint(46.2, 15.0),
        "RS" to GeoPoint(44.0, 21.0),
        "BA" to GeoPoint(43.9, 17.7),
        "ME" to GeoPoint(42.7, 19.4),
        "MK" to GeoPoint(41.6, 21.7),
        "AL" to GeoPoint(41.2, 20.2),
        "MD" to GeoPoint(47.4, 28.4),
        "UA" to GeoPoint(48.4, 31.2),
        "EE" to GeoPoint(58.6, 25.0),
        "LV" to GeoPoint(56.9, 24.6),
        "LT" to GeoPoint(55.2, 23.9),
        "TR" to GeoPoint(39.0, 35.2),
        "IL" to GeoPoint(31.5, 34.8),
        "AE" to GeoPoint(23.4, 53.8),
        "GE" to GeoPoint(42.3, 43.4),
        "AM" to GeoPoint(40.1, 45.0),
        "AZ" to GeoPoint(40.1, 47.6),
        "KZ" to GeoPoint(48.0, 66.9),
        "EG" to GeoPoint(26.8, 30.8),
        "MA" to GeoPoint(31.8, -7.1),
        "DZ" to GeoPoint(28.0, 1.7),
        "NG" to GeoPoint(9.1, 8.7),
        "ZA" to GeoPoint(-30.6, 22.9),
        "KE" to GeoPoint(-0.0, 37.9),
        "IN" to GeoPoint(20.6, 79.0),
        "PK" to GeoPoint(30.4, 69.3),
        "BD" to GeoPoint(23.7, 90.4),
        "LK" to GeoPoint(7.9, 80.8),
        "SG" to GeoPoint(1.4, 103.8),
        "MY" to GeoPoint(4.2, 102.0),
        "TH" to GeoPoint(15.9, 101.0),
        "VN" to GeoPoint(14.1, 108.3),
        "KH" to GeoPoint(12.6, 105.0),
        "ID" to GeoPoint(-0.8, 113.9),
        "PH" to GeoPoint(12.9, 121.8),
        "HK" to GeoPoint(22.3, 114.2),
        "TW" to GeoPoint(23.7, 121.0),
        "KR" to GeoPoint(35.9, 127.8),
        "JP" to GeoPoint(36.2, 138.3),
        "AU" to GeoPoint(-25.3, 133.8),
        "NZ" to GeoPoint(-40.9, 174.9)
    )

    private val COUNTRY_NAME_TO_CODE: Map<String, String> = mapOf(
        "united states" to "US",
        "usa" to "US",
        "canada" to "CA",
        "mexico" to "MX",
        "brazil" to "BR",
        "argentina" to "AR",
        "chile" to "CL",
        "colombia" to "CO",
        "peru" to "PE",
        "united kingdom" to "GB",
        "uk" to "GB",
        "ireland" to "IE",
        "france" to "FR",
        "germany" to "DE",
        "netherlands" to "NL",
        "belgium" to "BE",
        "luxembourg" to "LU",
        "switzerland" to "CH",
        "austria" to "AT",
        "spain" to "ES",
        "portugal" to "PT",
        "italy" to "IT",
        "malta" to "MT",
        "denmark" to "DK",
        "norway" to "NO",
        "sweden" to "SE",
        "finland" to "FI",
        "iceland" to "IS",
        "poland" to "PL",
        "czech republic" to "CZ",
        "czechia" to "CZ",
        "slovakia" to "SK",
        "hungary" to "HU",
        "romania" to "RO",
        "bulgaria" to "BG",
        "greece" to "GR",
        "cyprus" to "CY",
        "croatia" to "HR",
        "slovenia" to "SI",
        "serbia" to "RS",
        "albania" to "AL",
        "ukraine" to "UA",
        "estonia" to "EE",
        "latvia" to "LV",
        "lithuania" to "LT",
        "turkey" to "TR",
        "israel" to "IL",
        "united arab emirates" to "AE",
        "uae" to "AE",
        "georgia" to "GE",
        "egypt" to "EG",
        "south africa" to "ZA",
        "morocco" to "MA",
        "nigeria" to "NG",
        "india" to "IN",
        "singapore" to "SG",
        "malaysia" to "MY",
        "thailand" to "TH",
        "vietnam" to "VN",
        "indonesia" to "ID",
        "philippines" to "PH",
        "hong kong" to "HK",
        "taiwan" to "TW",
        "south korea" to "KR",
        "japan" to "JP",
        "australia" to "AU",
        "new zealand" to "NZ"
    )

    private val COUNTRY_NAME_COORDS: Map<String, GeoPoint> =
        COUNTRY_NAME_TO_CODE.mapValues { COUNTRY_CODE_COORDS.getValue(it.value) }
}

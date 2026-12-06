package app.surrealar.settings.model

import org.json.JSONObject
import java.util.Locale

/**
 * JSON codec for `external_bt_profiles`: the receiver model the user confirmed for each paired Bluetooth device,
 * keyed by its address (MAC). A Bluetooth receiver cannot self-identify (no Emlid HTTP channel over RFCOMM), so the
 * model — and therefore the antenna phase-centre offset — is remembered per device and restored on reconnect, instead
 * of silently inheriting whatever profile some other receiver left active.
 *
 * - addresses are stored lower-cased (MACs are case-insensitive);
 * - the value is an [ExternalReceiverProfile.prefKey]; an unknown key resolves to the default on read, so stale keys
 *   are harmless;
 * - corrupt or blank JSON reads as an empty map (never an exception).
 */
object BtReceiverProfilesCodec {

    private fun norm(address: String): String = address.trim().lowercase(Locale.ROOT)

    fun decode(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            val o = JSONObject(json)
            buildMap {
                for (key in o.keys()) {
                    val addr = key.trim()
                    val profileKey = o.optString(key, "").trim()
                    if (addr.isNotEmpty() && profileKey.isNotEmpty()) put(norm(addr), profileKey)
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun encode(map: Map<String, String>): String {
        val o = JSONObject()
        for ((addr, profileKey) in map) {
            val a = norm(addr)
            if (a.isNotEmpty() && profileKey.isNotBlank()) o.put(a, profileKey)
        }
        return o.toString()
    }

    /** [map] with [address] set to [profileKey] (address lower-cased). */
    fun with(map: Map<String, String>, address: String, profileKey: String): Map<String, String> =
        map + (norm(address) to profileKey)

    /** The profile remembered for [address] (case-insensitive), or null when none is stored. */
    fun profileKeyFor(map: Map<String, String>, address: String?): String? =
        address?.let { map[norm(it)] }
}

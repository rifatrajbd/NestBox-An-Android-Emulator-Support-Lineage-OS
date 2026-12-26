package app.nestbox.bridge

import app.nestbox.BuildConfig
import app.nestbox.engine.modern.GuestProps
import app.nestbox.vm.Catalog
import app.nestbox.vm.SpoofProfile
import java.util.Locale
import java.util.TimeZone

/**
 * Turns a [SpoofProfile] into guest system properties and shell commands.
 * Device identity is read-only (ro.*), so it applies from the next start. Carrier values are
 * live properties. Time zone and language are persistent properties: the guest reads the
 * language at start, the time zone is also changed live.
 */
object Spoof {
    private val PARTITIONS = listOf(
        "", "product.", "system.", "vendor.", "odm.", "system_ext.", "system_dlkm.", "vendor_dlkm.", "odm_dlkm.",
    )

    /** Properties set before boot, for a guest of Android API level [sdk]. */
    fun bootProps(p: SpoofProfile, sdk: Int): List<String> {
        val out = ArrayList<String>(identityProps(Catalog.identity(p.device) ?: Catalog.stockIdentity(sdk), sdk))
        // For the first start; later the machine's own saved value wins, and follows in liveCommands
        out += "persist.sys.timezone=${timeZone(p)}"
        val r = Catalog.region(p.region)
        if (r.code != "Off") {
            out += "persist.sys.locale=${r.locale}"
            out += "ro.product.locale=${r.locale}"
            out += carrierProps(r)
        }
        return out
    }

    /**
     * The device a machine presents itself as, the same in every place Android and its apps look
     * (Android warns when the partitions disagree). The security patch level stays the ROM's real one.
     */
    private fun identityProps(id: Catalog.Identity, sdk: Int): List<String> {
        val release = GuestProps.release(sdk)
        val build = id.buildId ?: Catalog.stockIdentity(sdk).buildId
        val number = id.buildNumber ?: "1"
        val out = ArrayList<String>()
        for (part in PARTITIONS) {
            out += "ro.product.${part}brand=${id.brand}"
            out += "ro.product.${part}manufacturer=${id.manufacturer}"
            out += "ro.product.${part}model=${id.model}"
            out += "ro.product.${part}device=${id.device}"
            out += "ro.product.${part}name=${id.product}"
            // ro.build.type itself stays: on "user" Android checks the vendor interface at every
            // start, which no Waydroid image passes ("There's an internal problem with your device")
            if (part.isNotEmpty()) out += "ro.${part}build.type=user"
            out += "ro.${part}build.tags=release-keys"
            if (build == null) continue
            out += "ro.${part}build.id=$build"
            out += "ro.${part}build.version.incremental=$number"
            out += "ro.${part}build.fingerprint=${id.brand}/${id.product}/${id.device}:$release/$build/$number:user/release-keys"
        }
        if (build != null) {
            out += "ro.build.display.id=$build"
            out += "ro.bootimage.build.fingerprint=${id.brand}/${id.product}/${id.device}:$release/$build/$number:user/release-keys"
            out += "ro.build.description=${id.product}-user $release $build $number release-keys"
        }
        out += "ro.build.product=${id.device}"
        out += "ro.build.flavor=${id.product}-user"
        out += "ro.build.user=nestbox"
        out += "ro.build.host=nestbox"
        out += "ro.product.board=${id.device}"
        // Needs the <kind>.nestbox.so links of scripts/patch_helper_names.py
        out += "ro.board.platform=nestbox"
        out += "ro.lineage.device=${id.device}"
        val name = "NestBox-${BuildConfig.VERSION_NAME}"
        for (k in listOf("ro.lineage.version", "ro.lineage.display.version", "ro.modversion")) out += "$k=$name"
        out += "ro.lineage.releasetype=NESTBOX"
        return out
    }

    /** Values that look like a phone at home; only what apps inside the machine see. */
    fun randomIdentity(p: SpoofProfile): SpoofProfile =
        Id.entries.fold(p.copy(device = Catalog.devices.filter { it != p.device }.random())) { q, id -> id.set(q, id.random()) }

    /**
     * What every device has from the factory, unless the user chose a value: made from the machine's own random
     * id, never from the phone, so no two machines share it and it stays the same.
     */
    private fun factory(vmId: String, what: String): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest("$what:$vmId".toByteArray())

    private fun serialOf(bytes: ByteArray) = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZ".let { letters ->
        bytes.take(14).joinToString("") { letters[(it.toInt() and 0xff) % letters.length].toString() }
    }

    /** Locally administered, unicast: the kind Android makes up for every Wi-Fi network */
    private fun macOf(bytes: ByteArray) = bytes.copyOf(6).also { it[0] = (it[0].toInt() and 0xfc or 0x02).toByte() }
        .joinToString(":") { "%02x".format(it) }

    fun serial(vmId: String, p: SpoofProfile): String = p.serial ?: serialOf(factory(vmId, "serial"))
    fun mac(vmId: String, p: SpoofProfile): String = p.mac ?: macOf(factory(vmId, "mac"))

    private fun random(n: Int) = ByteArray(n).also { java.security.SecureRandom().nextBytes(it) }

    /** The identifiers a user can set one by one, each with what it accepts and a random value. */
    enum class Id(val label: String, val hint: String, private val valid: Regex, val random: () -> String) {
        Serial("Serial number", "6 to 20 letters and digits", Regex("[0-9A-Za-z]{6,20}"), { serialOf(random(14)) }),
        AndroidId("Android ID", "16 digits 0-9 a-f", Regex("[0-9a-f]{16}"), { random(8).joinToString("") { "%02x".format(it) } }),
        // The second digit says the address is one device's own, not a group's
        Mac("MAC address", "Like 02:1a:2b:3c:4d:5e", Regex("[0-9a-f][02468ace](:[0-9a-f]{2}){5}"), { macOf(random(6)) }),
        Ip(
            "Local IP address", "Like 192.168.1.42",
            Regex("(192\\.168|10\\.B|172\\.(1[6-9]|2\\d|3[01]))\\.B\\.([2-9]|[1-9]\\d|1\\d\\d|2[0-4]\\d|25[0-4])".replace("B", "(\\d|[1-9]\\d|1\\d\\d|2[0-4]\\d|25[0-5])")),
            { "192.168.${listOf(0, 1, 1, 10, 31, 50, 68, 100).random()}.${20 + java.security.SecureRandom().nextInt(220)}" },
        );

        /** The value as it is stored, or null when it is not one */
        fun parse(text: String): String? = text.trim().let { if (this == Serial) it.uppercase(Locale.ROOT) else it.lowercase(Locale.ROOT) }.takeIf { valid.matches(it) }

        fun set(p: SpoofProfile, value: String?): SpoofProfile = when (this) {
            Serial -> p.copy(serial = value)
            AndroidId -> p.copy(androidId = value)
            Mac -> p.copy(mac = value)
            Ip -> p.copy(ip = value)
        }

        fun shown(vmId: String, p: SpoofProfile): String = when (this) {
            Serial -> serial(vmId, p)
            AndroidId -> p.androidId ?: "Made by the machine"
            Mac -> mac(vmId, p)
            Ip -> p.ip ?: "10.0.2.15"
        }
    }

    /** The machine's own addresses, for scripts/patch_helper_net.py. */
    fun netConfig(vmId: String, p: SpoofProfile): String = "mac=${mac(vmId, p)}\n" + p.ip?.let { "ip=$it\n" }.orEmpty()

    fun carrierProps(r: Catalog.Region): List<String> = listOf(
        "gsm.sim.operator.numeric=${Catalog.numeric(r)}",
        "gsm.sim.operator.alpha=${r.carrier}",
        "gsm.sim.operator.iso-country=${Catalog.country(r)}",
        "gsm.operator.numeric=${Catalog.numeric(r)}",
        "gsm.operator.alpha=${r.carrier}",
        "gsm.operator.iso-country=${Catalog.country(r)}",
        "gsm.sim.state=READY",
    )

    /** The time zone and language the guest should use: the region's, or the phone's when off. */
    fun timeZone(p: SpoofProfile): String = Catalog.region(p.region).let { if (it.code == "Off") TimeZone.getDefault().id else it.tz }
    fun locale(p: SpoofProfile): String = Catalog.region(p.region).let { if (it.code == "Off") Locale.getDefault().toLanguageTag() else it.locale }

    /**
     * Shell commands that give a running guest its time zone (run as root), through AlarmManager's
     * own shell command: its binder call numbers differ between Android versions. That goes first:
     * with the property already changed it sees nothing to do and the clock is never told.
     */
    fun timeZoneCommands(p: SpoofProfile): List<String> =
        timeZone(p).let { listOf("cmd alarm set-timezone $it", "setprop persist.sys.timezone $it") }

    /** Shell commands that apply the region to a running guest (run as root). */
    fun liveCommands(p: SpoofProfile): List<String> {
        val r = Catalog.region(p.region)
        val cmds = ArrayList<String>(timeZoneCommands(p))
        cmds += "setprop persist.sys.locale ${locale(p)}"
        if (r.code != "Off") carrierProps(r).forEach { kv ->
            val (k, v) = kv.split('=', limit = 2)
            cmds += "setprop $k ${quote(v)}"
        }
        return cmds
    }

    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}

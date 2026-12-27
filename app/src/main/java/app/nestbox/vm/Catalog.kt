package app.nestbox.vm

/** Fixed lists from the design (design/README.md §2.3, §2.5), with the systems the engine boots. */
object Catalog {
    /** The engine: Wayondroid's rootless container (tawcroot + userspace binder + gfxstream). */
    const val MODERN = "modern"

    const val REPO = "https://github.com/rifatrajbd/NestBox-An-Android-Emulator-Support-Lineage-OS"

    data class Mode(val id: String, val name: String, val sub: String)

    /**
     * The same system without the apps NestBox removes anyway: a smaller download. [hosted]: in the
     * roms release; otherwise it is only used when the user copied it to the phone.
     */
    data class Repack(val name: String, val sha256: String, val bytes: Long, val hosted: Boolean) {
        val url get() = MIRROR + name
    }

    /** Where a ROM comes from: a direct file, or the user's own file. */
    sealed interface Source {
        data class File(val url: String, val sha256: String, val bytes: Long, val repack: Repack? = null) : Source
        /** Waydroid's own release layout: a system zip and a vendor zip, each holding one .img. */
        data class Waydroid(val system: File, val vendor: File) : Source {
            val bytes get() = system.bytes + vendor.bytes
        }
        data object Import : Source
    }

    data class Rom(
        val id: String, val engine: String, val name: String, val tag: String, val short: String,
        val sub: String, val size: String, val source: Source, val gms: Boolean = false,
        /** Guest Android API level. */
        val sdk: Int = 33,
        /** Extra guest properties (applied on every start through nestbox.prop). */
        val props: List<String> = emptyList(),
        /** Guest paths removed before boot (bloat), through nestbox.remove. */
        val remove: List<String> = emptyList(),
        /** Commands run in the guest after it boots (exec). */
        val afterBoot: List<List<String>> = emptyList(),
        /** Kept for machines that already use it, but not offered for new machines. */
        val hidden: Boolean = false,
        /** The machine shows the phone's cameras. The driver's interface is Android 13's. */
        val camera: Boolean = sdk >= 33,
    )
    data class Preset(val id: String, val name: String, val cores: Int, val ramGb: Int, val fps: Int, val sub: String)
    data class Place(val name: String, val coords: String, val lat: Double?, val lng: Double?)
    data class Region(val code: String, val carrier: String, val mcc: String, val tz: String, val locale: String)

    val modes = listOf(
        Mode(MODERN, "Modern", "NestBox engine · Android 10 to 17 · several machines at once"),
    )

    /**
     * Android 16 apps a machine has no use for, deleted from its system before every boot (a no-op
     * once gone): backup, diagnostics, a second gallery, music, calendar,
     * recorder, wallpapers, webcam, wallet, screensaver, the Waydroid updater. Kept: launcher,
     * keyboard, WebView, Settings, Files, Contacts, Clock, Calculator, Glimpse, Jelly, ThemePicker.
     */
    private val A16_SLIM = listOf(
        "/system/system_ext/priv-app/Seedvault", "/system/priv-app/DeviceDiagnostics",
        "/system/system_ext/priv-app/EmergencyInfo",
        "/system/product/app/ApertureLensLauncher", "/system/product/app/Gallery2", "/system/product/app/Twelve",
        "/system/product/app/Etar", "/system/product/app/Recorder", "/system/product/app/Backgrounds",
        "/system/priv-app/DeviceAsWebcam", "/system/system_ext/priv-app/QuickAccessWallet",
        "/system/product/app/PhotoTable", "/system/app/EasterEgg", "/system/priv-app/LiveWallpapersPicker",
        "/system/priv-app/DynamicSystemInstallationService", "/system/system_ext/priv-app/WaydroidUpdater",
        // "Welcome to LineageOS", in place of which a machine has NestBox's first-start screens
        "/system/system_ext/priv-app/LineageSetupWizard",
    )

    /** The same for Android 10, whose apps have other names and places. */
    private val A10_SLIM = listOf(
        "/system/app/BoringdroidSystemUIApk", "/system/app/NfcNci", "/system/app/OsuLogin", "/system/app/SecureElement",
        "/system/app/SimAppDialog", "/system/app/Terminal", "/system/app/Traceur", "/system/priv-app/WaydroidUpdater",
        "/system/product/app/Email", "/system/product/app/Exchange2", "/system/product/app/GoogleCalendarSyncAdapter",
        "/system/product/app/GoogleContactsSyncAdapter", "/system/product/app/GoogleTTS",
        "/system/product/priv-app/Camera2", "/system/product/priv-app/GoogleOneTimeInitializer",
        "/system/product/priv-app/GooglePartnerSetup", "/system/product/priv-app/GoogleRestore",
        // Waydroid's desktop mode: with this feature every app opens in a small window
        "/system/etc/permissions/android.software.freeform_window_management.xml",
        // Google's own first-start screens, in place of which a machine has NestBox's
        "/system/product/priv-app/SetupWizard",
    )

    /** Google apps that run in the background and are not needed for Play Store and Play Services. */
    private val A16_GOOGLE_SLIM = listOf(
        "/system/product/priv-app/Velvet", "/system/product/app/SpeechServicesByGoogle",
        "/system/product/app/talkback", "/system/product/priv-app/Wellbeing", "/system/product/priv-app/GoogleRestore",
        "/system/product/app/MarkupGoogle_v2", "/system/product/priv-app/AndroidAutoStub",
        "/system/product/app/PrebuiltExchange3Google",
        // Google's first-start wizard, which Android 17 has here
        "/system/system_ext/priv-app/SetupWizard",
    )

    /** Android 13 with Google: its first-start wizard, and restoring from another phone. */
    private val A13_GOOGLE_SLIM = listOf(
        "/system/system_ext/priv-app/SetupWizard", "/system/product/priv-app/GoogleRestore",
    )

    /**
     * What a machine set up by this version also goes without: everything that is not needed to run
     * apps. Only for new machines, so nobody loses an app they already use. Kept: launcher, keyboard,
     * WebView, Settings, Files, Gallery, Browser, wallpapers, and the Play Store with its services.
     */
    val SLIM_NEW: List<String> = listOf(
        // printing, backup, wallpapers, screensavers, wallet, emergency info
        "PrintSpooler", "PrintRecommendationService", "GooglePrintRecommendationService", "BuiltInPrintService",
        "WallpaperBackup", "SharedStorageBackup", "Seedvault", "LocalContactsBackup", "LiveWallpapersPicker",
        "Backgrounds", "BasicDreams", "PhotoTable", "QuickAccessWallet", "EmergencyInfo", "AccessibilityMenu",
        "BookmarkProvider", "EasterEgg", "DynamicSystemInstallationService", "WaydroidUpdater",
        // apps
        "ApertureLensLauncher", "Camelot", "DeskClock", "Etar", "ExactCalculator", "Recorder",
        "messaging", "Contacts", "Dialer", "Eleven",
        // Google's, beside the Play Store and Play Services
        "Messages", "GoogleContacts", "GoogleDialer", "Velvet", "SpeechServicesByGoogle", "GoogleFeedback",
        "AndroidSystemIntelligence_Features", "PrivateComputeServices", "CarrierServicesGoogle", "Turbo",
        "AndroidAutoStub", "GoogleLocationHistory",
    ).flatMap { app ->
        listOf("/system", "/system/product", "/system/system_ext").flatMap { listOf("$it/app/$app", "$it/priv-app/$app") }
    }

    /** USB debugging on: Android 16 only asks to allow a computer over ADB with it. */
    private val A16_AFTER_BOOT = listOf(listOf("settings", "put", "global", "adb_enabled", "1"))

    val roms = listOf(
        Rom(
            "a13gapps", MODERN, "Android 13 + Google", "STABLE", "13 GApps",
            "Pixel 7a · Play Store · 64-bit apps only · 0.9 GB download", "0.9 GB",
            // Official Waydroid build, like 13 Lite. The one with 32-bit apps can't record or play video:
            // its media service is 32-bit, which does not run here.
            Source.Waydroid(
                Source.File("$WAYDROID/system/lineage/waydroid_arm64_only/lineage-20.0-20260927-GAPPS-waydroid_arm64_only-system.zip/download", "29bf7d8b0a795f2b6972acc6bebb3607afc357b8d91a5e95310335bda87a728d", 1_176_311_793,
                    repack = Repack("nestbox-13-google-system.zip", "5c4629f8aa0ec1ebde6225c5bfda88b26e3835c365a72c0e8ff9a1477c6c2b81", 805_569_128, hosted = true)),
                Source.File("$WAYDROID/vendor/waydroid_arm64_only/lineage-20.0-20260927-MAINLINE-waydroid_arm64_only-vendor.zip/download", "bd502c53ada5019e0fad3beb6feb248ce45c9ea500870f4725e0d12624baef0a", 77_357_342),
            ),
            gms = true, remove = A13_GOOGLE_SLIM,
        ),
        Rom(
            "a13lite", MODERN, "Android 13 Lite", "STABLE", "13 Lite",
            "Pixel 7a · no Google · 64-bit apps only · 0.7 GB download", "0.7 GB",
            // Official Waydroid build. 64-bit only: less memory, but 32-bit-only apps won't install.
            Source.Waydroid(
                Source.File("$WAYDROID/system/lineage/waydroid_arm64_only/lineage-20.0-20260927-VANILLA-waydroid_arm64_only-system.zip/download", "a7806741ea8ca5be917d0c66b031d97a60abb7a95031ca5b35c40620b6273ccd", 733_009_660,
                    repack = Repack("nestbox-13-lite-system.zip", "b49d1200fe8aa5da650b4dd73f9a3015e913f837ee35bf0d70d4e41ef75e6bcb", 656_302_046, hosted = true)),
                Source.File("$WAYDROID/vendor/waydroid_arm64_only/lineage-20.0-20260927-MAINLINE-waydroid_arm64_only-vendor.zip/download", "bd502c53ada5019e0fad3beb6feb248ce45c9ea500870f4725e0d12624baef0a", 77_357_342),
            ),
        ),
        Rom(
            "a13mini", MODERN, "Android 13 Mini", "TEST", "13 Mini",
            "Pixel 7a · smallest · no Google, Bluetooth or NFC · 0.6 GB download", "0.6 GB",
            // 13 Lite without what a machine inside an app can never use
            Source.File("${MIRROR}nestbox-13-mini.vrom", "db1eeeefbf30e676f741d2c49d34a1ad5d759dac027db9f82e0c446b1a18d420", 595_629_001),
        ),
        Rom(
            "a16gapps", MODERN, "Android 16 + Google", "STABLE", "16 GApps",
            "Pixel 10a · Play Store · 1.4 GB download", "1.4 GB",
            // github.com/WayDroid-ATV/waydroid-builds: Lite is on the NestBox mirror with the author's permission.
            Source.Waydroid(
                Source.File("$A16/system/waydroid_arm64/lineage-23.2-20260313-GAPPS-waydroid_arm64-system.zip/download", "d1a408e13f90b4d7c1ca952c542144ee89180c8e2e3ad0fad4a5dc6e2fd19b17", 1_236_307_076,
                    repack = Repack("nestbox-16-google-system.zip", "82c3e3749da904f141aee9c4553aabac38a4a49676aa5dc89cb3eaab02d245bb", 1_033_437_292, hosted = false)),
                Source.File("$A16/vendor/waydroid_arm64/lineage-23.2-20260313-MAINLINE-waydroid_arm64-vendor.zip/download", "8b942dffd8531ccdeccedd64b5dafa6e11074ac44b428b5afcf0aa02d9d11822", 154_046_093),
            ),
            gms = true, sdk = 36, remove = A16_SLIM + A16_GOOGLE_SLIM, afterBoot = A16_AFTER_BOOT, hidden = true,
        ),
        Rom(
            "a17gapps", MODERN, "Android 17 + Google", "TEST", "17 GApps",
            "Pixel 10a · Play Store · 64-bit apps only · 1.1 GB download", "1.1 GB",
            // github.com/webOS-ports/waydroid-images. 64-bit only, like Android 17 on a Pixel.
            Source.Waydroid(
                Source.File("$A17-gapps-r2/lineage-24.2-20261226-r2-GAPPS-waydroid_arm64_only-system.zip", "e4317af98b3706830fd6a1bab253bb561046bfe3c473a001d30624b298ab856f", 1_311_485_888,
                    repack = Repack("nestbox-17-google-system.zip", "d013355825d1ceb2d2a049f15832840d9095a9f20c44a4155ed29869d7bb8e31", 1_022_206_094, hosted = true)),
                Source.File("$A17/lineage-24.2-20261226-waydroid_arm64_only-vendor.zip", "6cc4eefa77edf787a444075f611e09e9bbb740285ef79840e65db94f27e72210", 96_216_059),
            ),
            gms = true, sdk = 37, remove = A16_SLIM + A16_GOOGLE_SLIM, afterBoot = A16_AFTER_BOOT,
        ),
        Rom(
            "a17lite", MODERN, "Android 17 Lite", "TEST", "17 Lite",
            "Pixel 10a · no Google · 64-bit apps only · 1.0 GB download", "1.0 GB",
            Source.Waydroid(
                Source.File("$A17/lineage-24.2-20261226-VANILLA-waydroid_arm64_only-system.zip", "de6f74b8cab8413b741f878a3536f6c7a85d08d61894f8eaccb35b79668ae4c5", 979_363_914,
                    repack = Repack("nestbox-17-lite-system.zip", "3cbbf1225185b2fe61f5cf823ade6656ba8340a237e75a16123d6492126cec41", 885_754_235, hosted = true)),
                Source.File("$A17/lineage-24.2-20261226-waydroid_arm64_only-vendor.zip", "6cc4eefa77edf787a444075f611e09e9bbb740285ef79840e65db94f27e72210", 96_216_059),
            ),
            sdk = 37, remove = A16_SLIM, afterBoot = A16_AFTER_BOOT,
        ),
        Rom(
            "a17mini", MODERN, "Android 17 Mini", "TEST", "17 Mini",
            "Pixel 10a · lightest · no Google, camera, Bluetooth or NFC · 0.8 GB download", "0.8 GB",
            // 17 Lite without everything apps can do without
            Source.Waydroid(
                Source.File("${MIRROR}nestbox-17-mini-system.zip", "ff41e50bad5ece1ac25f3c3b7a865493d9c56e7a1c0d0988b10a6b9aed13f81c", 714_177_948),
                Source.File("${MIRROR}nestbox-17-mini-vendor.zip", "aaa1a712aa7265230e4be000208cf6bb63070d6456e7c5d629f233b7f4f64ba1", 71_254_134),
            ),
            sdk = 37, props = listOf("config.disable_cameraservice=true"), remove = A16_SLIM, afterBoot = A16_AFTER_BOOT, camera = false,
        ),
        Rom(
            "a16lite", MODERN, "Android 16 Lite", "STABLE", "16 Lite",
            "Pixel 10a · no Google · 1.1 GB download", "1.1 GB",
            Source.Waydroid(
                Source.File("$A16/system/waydroid_arm64/lineage-23.2-20260313-VANILLA-waydroid_arm64-system.zip/download", "7f6e0c1143f5360251992bf97521b0fdb7381f7cc2d1b326bd93f30ae7f3ddd5", 927_771_924,
                    repack = Repack("nestbox-16-lite-system.zip", "f59a61667a5ed578579411ce37e98f5bcd2d530cea042e337d6bc64885c1c19a", 890_790_595, hosted = true)),
                Source.File("$A16/vendor/waydroid_arm64/lineage-23.2-20260313-MAINLINE-waydroid_arm64-vendor.zip/download", "8b942dffd8531ccdeccedd64b5dafa6e11074ac44b428b5afcf0aa02d9d11822", 154_046_093),
            ),
            sdk = 36, remove = A16_SLIM, afterBoot = A16_AFTER_BOOT,
        ),
        Rom(
            "a10gapps", MODERN, "Android 10 + Google", "STABLE", "10 GApps",
            "Pixel 4a · Play Store · for older apps · no camera · 0.8 GB download", "0.8 GB",
            // Official Waydroid build. No camera driver; ANGLE, for the GPU, comes with NestBox.
            Source.Waydroid(
                Source.File("$WAYDROID/system/lineage/waydroid_arm64/lineage-17.1-20220723-GAPPS-waydroid_arm64-system.zip/download", "c8f01418cd6c7bfa3fd0f55a72a2da1225626e79b331f11dad2f0c86e63355f3", 908_680_142,
                    repack = Repack("nestbox-10-google-system.zip", "42873dee84ce9271a329b89a834cf80f084d40b5da2cfea09245c70f080bfc27", 705_560_178, hosted = true)),
                Source.File("$WAYDROID/vendor/waydroid_arm64/lineage-17.1-20220723-MAINLINE-waydroid_arm64-vendor.zip/download", "4a40747f9a9a5ecdc7d881cf546232a9a8ff68b90ecd489a90f6d6499175da21", 79_475_718),
            ),
            gms = true, sdk = 29, remove = A10_SLIM,
        ),
        Rom("a13imp", MODERN, "Import ROM", "FILE", "13 Custom", "your own .vrom file", "local file", Source.Import),
    )

    private const val WAYDROID = "https://sourceforge.net/projects/waydroid/files/images"
    private const val A17 = "https://github.com/webOS-ports/waydroid-images/releases/download/lineage-24.2-20261226"
    private const val A16 = "https://sourceforge.net/projects/waydroid-atv/files/images"

    val presets = listOf(
        Preset("battery", "Battery", 2, 2, 30, "2 cores · 2 GB cap · 30 fps · pauses when hidden"),
        Preset("balanced", "Balanced", 4, 3, 60, "4 cores · 3 GB cap · 60 fps"),
        Preset("perf", "Performance", 6, 4, 90, "6 cores · 4 GB cap · 90 fps · runs warmer"),
        Preset("max", "Max", 8, 6, 120, "8 cores · 6 GB cap · up to 120 fps · for 12 GB+ phones, runs hot"),
    )

    /** Every frame is copied out of the guest: 540p has 0.56 times the pixels of 720p, 1080p 2.25 times. */
    val resolutions = listOf("540×1200", "720×1600", "900×2000", "1080×2400")
    fun resolutionNote(res: String) = when (res) {
        "540×1200" -> "Fastest · for low-end phones"
        "720×1600" -> "Recommended"
        "1080×2400" -> "Sharpest · slowest"
        else -> ""
    }

    val places = listOf(
        Place("Real location", "device GPS", null, null),
        Place("Tokyo", "35.6812, 139.7671", 35.6812, 139.7671),
        Place("London", "51.5072, -0.1276", 51.5072, -0.1276),
        Place("New York", "40.7128, -74.0060", 40.7128, -74.0060),
        Place("Dhaka", "23.8103, 90.4125", 23.8103, 90.4125),
    )

    val regions = listOf(
        Region("Off", "Real SIM", "—", "Device", "Device"),
        Region("JP", "NTT docomo", "440 / 10", "Asia/Tokyo", "ja-JP"),
        Region("US", "T-Mobile", "310 / 260", "America/New_York", "en-US"),
        Region("GB", "EE", "234 / 30", "Europe/London", "en-GB"),
        Region("BD", "Grameenphone", "470 / 01", "Asia/Dhaka", "bn-BD"),
    )

    val devices = listOf("Real device", "Xiaomi 14", "Pixel 8", "Galaxy S24")

    /** What a spoofed device reports (ro.product.*). */
    data class Identity(
        val brand: String, val manufacturer: String, val model: String, val device: String, val product: String,
        /** Build ID and number of the device's own software; the [stockIdentity] one's are used without. */
        val buildId: String? = null, val buildNumber: String? = null,
    )

    /**
     * What a machine is when no device is chosen: the newest Pixel that shipped with its Android
     * version. The builds are Google's published ones (developers.google.com/android/images).
     */
    fun stockIdentity(sdk: Int): Identity = when {
        sdk >= 36 -> Identity("google", "Google", "Pixel 10a", "stallion", "stallion", "CP1A.260305.018", "14887507")
        sdk >= 33 -> Identity("google", "Google", "Pixel 7a", "lynx", "lynx", "TQ3A.230901.001", "10750268")
        else -> Identity("google", "Google", "Pixel 4a", "sunfish", "sunfish", "QD4A.200805.003", "6598198")
    }

    /** The name shown for a [devices] entry: machines that spoof nothing are a Pixel. */
    fun deviceLabel(device: String, sdk: Int) = if (device == devices[0]) stockIdentity(sdk).model + " (default)" else device

    fun identity(device: String): Identity? = when (device) {
        "Xiaomi 14" -> Identity("Xiaomi", "Xiaomi", "23127PN0CG", "houji", "houji_global")
        "Pixel 8" -> Identity("google", "Google", "Pixel 8", "shiba", "shiba")
        "Galaxy S24" -> Identity("samsung", "samsung", "SM-S921B", "e1s", "e1sxxx")
        else -> null
    }

    /** MCC+MNC as one number ("440 / 10" -> "44010") and the SIM country for a region. */
    fun numeric(r: Region) = r.mcc.filter { it.isDigit() }
    fun country(r: Region) = r.code.lowercase(java.util.Locale.ROOT)

    /**
     * Copies of the official Waydroid downloads on NestBox's GitHub (release "roms"), tried first
     * because GitHub is much faster than SourceForge; same SHA-256 checks. Systems: see [Repack]. The Android 16 Lite
     * files are WayDroid-ATV builds, copied with their author's permission; the Android 17 ones are webOS-ports builds.
     */
    private const val MIRROR = "$REPO/releases/download/roms/"
    private val MIRRORS = mapOf(
        "$A17/lineage-24.2-20261226-waydroid_arm64_only-vendor.zip" to "a17-vendor.zip",
        "$A16/vendor/waydroid_arm64/lineage-23.2-20260313-MAINLINE-waydroid_arm64-vendor.zip/download" to "a16-vendor.zip",
        "$WAYDROID/vendor/waydroid_arm64_only/lineage-20.0-20260927-MAINLINE-waydroid_arm64_only-vendor.zip/download" to "a13lite-vendor.zip",
        "$WAYDROID/vendor/waydroid_arm64/lineage-17.1-20220723-MAINLINE-waydroid_arm64-vendor.zip/download" to "a10gapps-vendor.zip",
    )

    fun mirrorOf(url: String): String? = MIRRORS[url]?.let { MIRROR + it }

    /** Old ROM ids from phase 1–2 builds map onto what exists now. */
    /** Systems that no longer exist (Classic 8.1, the Pixel Experience port) map onto Android 13. */
    fun rom(id: String) = roms.firstOrNull { it.id == id } ?: roms.first()

    fun romsFor(engine: String) = roms.filter { it.engine == engine && !it.hidden }
    fun mode(id: String) = modes.firstOrNull { it.id == id } ?: modes.first()
    fun preset(id: String) = presets.firstOrNull { it.id == id } ?: presets[1]
    fun place(name: String) = places.firstOrNull { it.name == name } ?: places.first()
    fun region(code: String) = regions.firstOrNull { it.code == code } ?: regions.first()
}

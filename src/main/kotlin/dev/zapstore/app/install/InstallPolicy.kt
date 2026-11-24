package dev.zapstore.app.install

import dev.zapstore.app.apk.ApkIdentity
import dev.zapstore.app.apk.ApkVerifier
import dev.zapstore.app.apk.ListedApk

/** What the device already has for one package. [installed] is false when the package is absent. */
data class InstallOrigin(
    val installed: Boolean,
    val versionCode: Long = 0,
    val installingPackage: String? = null,
    val updateOwner: String? = null,
    val certificates: Set<String> = emptySet(),
)

enum class BlockReason {
    Platform,
    /** The installed copy shares no key with the listing or the listed APK; only a reinstall takes it. */
    Signer,
    Downgrade,
    MissingFile,
    /** The file's own version code is not the one the listing states. */
    VersionMismatch,
    Banned,
    NotListed,
    /** The C1 proof does not verify against the downloaded APK's certificate. */
    Proof,
}

sealed class InstallPlan {
    data object FirstInstall : InstallPlan()
    data object Silent : InstallPlan()
    data object Takeover : InstallPlan()
    data class Blocked(val reason: BlockReason) : InstallPlan()
}

/**
 * Android's install floor. API 31–33 have none. API 34 rejects `targetSdk` below 23.
 * API 35 and later reject below 24.
 */
fun platformFloor(deviceSdk: Int): Int? = when {
    deviceSdk >= 35 -> 24
    deviceSdk >= 34 -> 23
    else -> null
}

/**
 * Classify one install before a session is opened.
 * [apk] is null before download. [listedTargetSdk] is the listing's `target_platform_version`, 0 when
 * it has none: it lets the platform block come before the download, and the file's own value replaces it
 * once the file is on disk. [listedChain] is the listed signer and its declared ancestors; an installed
 * app must share one of them before anything downloads.
 */
fun installPlan(
    deviceSdk: Int,
    ourPackage: String,
    packageId: String,
    origin: InstallOrigin,
    listedVersionCode: Long,
    listedHash: String?,
    listedCertificate: String?,
    listedChain: List<String> = listOfNotNull(listedCertificate),
    banned: Boolean = false,
    apk: ApkIdentity? = null,
    listedTargetSdk: Int = 0,
): InstallPlan {
    if (banned) return InstallPlan.Blocked(BlockReason.Banned)
    if (listedHash.isNullOrBlank() || listedCertificate.isNullOrBlank()) {
        return InstallPlan.Blocked(BlockReason.MissingFile)
    }
    if (origin.installed && listedVersionCode < origin.versionCode) {
        return InstallPlan.Blocked(BlockReason.Downgrade)
    }
    if (origin.installed && origin.certificates.isNotEmpty()) {
        val installed = origin.certificates.map { it.lowercase() }
        if (listedChain.none { it.lowercase() in installed }) return InstallPlan.Blocked(BlockReason.Signer)
    }
    val target = apk?.targetSdk?.takeIf { it > 0 } ?: listedTargetSdk
    val floor = platformFloor(deviceSdk)
    if (floor != null && target in 1 until floor) return InstallPlan.Blocked(BlockReason.Platform)
    if (apk != null) {
        val listed = ListedApk(packageId, listedHash, listedCertificate)
        val sameFile = apk.packageId == packageId && apk.sha256.equals(listedHash, ignoreCase = true)
        val sameCert = listedCertificate.lowercase() in apk.currentCertificates.map { it.lowercase() }
        // A file the listed key did not sign is not the listed app, whatever its hash says.
        if (!sameFile || !sameCert) return InstallPlan.Blocked(BlockReason.NotListed)
        // The listing's version code decides what is offered, so the file has to carry the same one.
        if (apk.versionCode > 0 && apk.versionCode != listedVersionCode) {
            return InstallPlan.Blocked(BlockReason.VersionMismatch)
        }
        if (apk.minSdk > deviceSdk) return InstallPlan.Blocked(BlockReason.Platform)
        if (!ApkVerifier.isInstallable(apk, listed, origin.certificates, origin.installed)) {
            return InstallPlan.Blocked(BlockReason.Signer)
        }
    }
    if (!origin.installed) return InstallPlan.FirstInstall
    val ours = origin.installingPackage == ourPackage
    val foreignOwner = !origin.updateOwner.isNullOrBlank() && origin.updateOwner != ourPackage
    return if (ours && !foreignOwner) InstallPlan.Silent else InstallPlan.Takeover
}

/** An update Zapstore can commit without the Android installer dialog. */
fun isSilentUpdate(
    ourPackage: String,
    packageId: String,
    installingPackage: String?,
    updateOwner: String?,
    listedVersionCode: Long,
    installedVersionCode: Long,
    listedHash: String?,
    listedCertificate: String?,
): Boolean = installPlan(
    deviceSdk = 34,
    ourPackage = ourPackage,
    packageId = packageId,
    origin = InstallOrigin(
        installed = true,
        versionCode = installedVersionCode,
        installingPackage = installingPackage,
        updateOwner = updateOwner,
    ),
    listedVersionCode = listedVersionCode,
    listedHash = listedHash,
    listedCertificate = listedCertificate,
) is InstallPlan.Silent

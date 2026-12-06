package com.familytv.phone.family

import android.app.Activity
import android.util.Log
import com.familytv.shared.FirestoreNames
import com.familytv.shared.PairingLink
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.firebase.Firebase
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.firestore
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The admin pairs a TV: scan the QR it shows, then create tvs/{tvId} with the code from the QR. */
object TvPairing {

    sealed interface Scan {
        data class Found(val link: PairingLink) : Scan
        /** A QR code, but not one of a family TV. */
        data object NotATv : Scan
        data object Cancelled : Scan
        /** Google Play services is still downloading the scanner; try again in a minute. */
        data object ScannerDownloading : Scan
    }

    /**
     * Google's code scanner (Play services): it opens its own camera screen, so the app needs
     * no camera permission.
     */
    suspend fun scan(activity: Activity): Scan {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        val scanner = GmsBarcodeScanning.getClient(activity, options)
        val text = try {
            suspendCancellableCoroutine<String?> { cont ->
                scanner.startScan()
                    .addOnSuccessListener { cont.resume(it.rawValue) }
                    .addOnCanceledListener { cont.resume(null) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            } ?: return Scan.Cancelled
        } catch (e: MlKitException) {
            if (e.errorCode != MlKitException.UNAVAILABLE) throw e
            Log.i(TAG, "Code scanner not downloaded yet; asking Play services for it")
            ModuleInstall.getClient(activity)
                .installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
            return Scan.ScannerDownloading
        }
        val link = PairingLink.parse(text) ?: return Scan.NotATv
        return Scan.Found(link)
    }

    /**
     * Creates tvs/{tvId} and removes the used code, in one write. Firestore refuses it (PERMISSION_DENIED)
     * unless the user is the admin and the code is the one the TV shows now.
     */
    suspend fun pair(link: PairingLink, name: String, adminUid: String) {
        val db = Firebase.firestore
        val batch = db.batch()
        batch.set(
            db.collection(FirestoreNames.TVS).document(link.tvId),
            mapOf(
                FirestoreNames.Tv.NAME to name,
                FirestoreNames.Tv.PAIRED_BY to adminUid,
                FirestoreNames.Tv.PAIRED_AT to FieldValue.serverTimestamp(),
                FirestoreNames.Tv.PAIRING_CODE to link.code,
            ),
        )
        batch.delete(db.collection(FirestoreNames.PAIRING).document(link.tvId))
        batch.commit().await()
        Log.i(TAG, "Paired TV ${link.tvId} as $name")
    }

    private const val TAG = "FamilyTvPairing"
}

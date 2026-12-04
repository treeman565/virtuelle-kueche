package de.virtuellekueche.app.data

import android.content.Context
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode as MlBarcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import de.virtuellekueche.app.domain.Barcode
import de.virtuellekueche.app.domain.OpenFoodFactsParser
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** Ergebnis eines Barcode-Scans. */
sealed interface ScanErgebnis {
    data class Gefunden(val ean: String, val name: String, val lagerortId: String?, val ausEigenerListe: Boolean) : ScanErgebnis
    data class Unbekannt(val ean: String) : ScanErgebnis
    data object Abgebrochen : ScanErgebnis
    data class Fehler(val text: String) : ScanErgebnis
}

/**
 * Scannt einen Strichcode mit dem Google-Scanner (läuft auf dem Gerät, braucht
 * keine Kamera-Berechtigung) und schlägt das Produkt nach: zuerst in der
 * eigenen Liste in Firebase, dann bei Open Food Facts.
 */
class ProduktSuche(private val repo: VorratRepository = VorratRepository()) {

    suspend fun scannen(context: Context): ScanErgebnis {
        val optionen = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(MlBarcode.FORMAT_EAN_13, MlBarcode.FORMAT_EAN_8, MlBarcode.FORMAT_UPC_A, MlBarcode.FORMAT_UPC_E)
            .build()
        val code = try {
            GmsBarcodeScanning.getClient(context, optionen).startScan().await().rawValue
        } catch (e: MlKitException) {
            if (e.errorCode == MlKitException.CODE_SCANNER_CANCELLED) return ScanErgebnis.Abgebrochen
            return ScanErgebnis.Fehler("Der Scanner konnte nicht starten. Beim ersten Mal lädt das Handy ihn kurz herunter, versuch es gleich noch einmal.")
        } catch (e: Exception) {
            return ScanErgebnis.Fehler("Der Scanner konnte nicht starten: ${e.message ?: e::class.simpleName}")
        }
        if (code == null || !Barcode.gueltig(code)) return ScanErgebnis.Fehler("Das war kein Lebensmittel-Strichcode. Versuch es mit dem Code auf der Packung.")
        return nachschlagen(code)
    }

    suspend fun nachschlagen(ean: String): ScanErgebnis {
        repo.produktLaden(ean)?.takeIf { it.name.isNotBlank() }?.let {
            return ScanErgebnis.Gefunden(ean, it.name, it.lagerortId.ifEmpty { null }, ausEigenerListe = true)
        }
        val name = openFoodFacts(ean) ?: return ScanErgebnis.Unbekannt(ean)
        return ScanErgebnis.Gefunden(ean, name, null, ausEigenerListe = false)
    }

    private suspend fun openFoodFacts(ean: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://world.openfoodfacts.org/api/v2/product/$ean.json?fields=product_name,product_name_de,generic_name_de,brands,quantity")
            val verbindung = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                // Open Food Facts bittet um eine erkennbare App-Kennung.
                setRequestProperty("User-Agent", "VirtuelleKueche/1.0 (Android)")
            }
            try {
                if (verbindung.responseCode != 200) return@runCatching null
                OpenFoodFactsParser.name(verbindung.inputStream.bufferedReader().use { it.readText() })
            } finally {
                verbindung.disconnect()
            }
        }.getOrNull()
    }
}


package de.virtuellekueche.app.domain

import org.json.JSONObject

/**
 * Schlüssel, unter dem sich die App eine Bonzeile merkt. Groß-/Kleinschreibung,
 * Satzzeichen und doppelte Leerzeichen spielen keine Rolle, damit
 * "Kühne Röstzw 100 Gramm" und "KÜHNE RÖSTZW  100 GRAMM" gleich behandelt werden.
 * Das Ergebnis ist auch als Firestore-Dokument-ID gültig (kein "/").
 */
object BonSchluessel {
    fun von(bonText: String): String =
        bonText.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .take(150)
}

/** Strichcodes auf Lebensmitteln (EAN-13, EAN-8, UPC-A, UPC-E). */
object Barcode {
    fun gueltig(code: String): Boolean = code.length in setOf(6, 8, 12, 13) && code.all { it.isDigit() }
}

/** Antwort von Open Food Facts (https://world.openfoodfacts.org), auf das Nötige reduziert. */
object OpenFoodFactsParser {

    /** Liefert einen lesbaren Produktnamen wie "Kühne Röstzwiebeln 100 g" oder null, wenn das Produkt unbekannt ist. */
    fun name(antwort: String): String? {
        val json = runCatching { JSONObject(antwort) }.getOrNull() ?: return null
        if (json.optInt("status", 0) != 1) return null
        val p = json.optJSONObject("product") ?: return null
        val produkt = p.text("product_name_de") ?: p.text("product_name") ?: p.text("generic_name_de") ?: return null
        val marke = p.text("brands")?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val menge = p.text("quantity")
        return buildString {
            if (marke != null && !produkt.contains(marke, ignoreCase = true)) append(marke).append(' ')
            append(produkt)
            if (menge != null && !produkt.contains(menge, ignoreCase = true)) append(' ').append(menge)
        }.replace(Regex("\\s+"), " ").trim()
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }
}

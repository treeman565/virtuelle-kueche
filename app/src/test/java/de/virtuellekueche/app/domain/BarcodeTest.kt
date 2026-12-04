package de.virtuellekueche.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeTest {

    @Test fun schluesselIgnoriertSchreibweise() {
        assertEquals("kühne röstzw 100 gramm", BonSchluessel.von("  KÜHNE Röstzw  100 Gramm "))
        assertEquals(BonSchluessel.von("Hell Yeah! B 0,5 Liter"), BonSchluessel.von("hell yeah b 0 5 liter"))
        assertFalse(BonSchluessel.von("A/B").contains('/'))
    }

    @Test fun barcodePruefung() {
        assertTrue(Barcode.gueltig("4000400130303"))
        assertTrue(Barcode.gueltig("40084015"))
        assertFalse(Barcode.gueltig("12ab"))
        assertFalse(Barcode.gueltig(""))
    }

    @Test fun openFoodFactsMitMarkeUndMenge() {
        val antwort = """
            {"status": 1, "product": {"product_name_de": "Röstzwiebeln", "product_name": "Fried onions",
             "brands": "Kühne, Carl Kühne KG", "quantity": "100 g"}}
        """.trimIndent()
        assertEquals("Kühne Röstzwiebeln 100 g", OpenFoodFactsParser.name(antwort))
    }

    @Test fun openFoodFactsOhneDeutschenNamen() {
        val antwort = """{"status": 1, "product": {"product_name": "Pfanner Bio Apfelsaft", "brands": "Pfanner", "quantity": "1 l"}}"""
        assertEquals("Pfanner Bio Apfelsaft 1 l", OpenFoodFactsParser.name(antwort))
    }

    @Test fun openFoodFactsUnbekannt() {
        assertNull(OpenFoodFactsParser.name("""{"status": 0, "status_verbose": "product not found"}"""))
        assertNull(OpenFoodFactsParser.name("kein json"))
    }
}

package de.virtuellekueche.app.data

import android.graphics.Bitmap
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import de.virtuellekueche.app.domain.BonErgebnis
import de.virtuellekueche.app.domain.BonParser
import de.virtuellekueche.app.domain.BonPrompt
import de.virtuellekueche.app.domain.ProduktErgebnis
import de.virtuellekueche.app.domain.ProduktParser
import de.virtuellekueche.app.domain.ProduktPrompt
import kotlinx.coroutines.delay
import kotlin.coroutines.cancellation.CancellationException

/** Liest einen Kassenbon von einem Foto. */
interface BonErkennung {
    suspend fun erkennen(foto: Bitmap): BonErgebnis
}

/**
 * Gemini über Firebase AI Logic. Der Zugang läuft über das Firebase-Projekt,
 * es liegt also kein API-Schlüssel in der App.
 */
class GeminiBonErkennung : BonErkennung {
    override suspend fun erkennen(foto: Bitmap): BonErgebnis =
        BonParser.parse(Gemini.fotoFragen(foto, BonPrompt.text))
}

/** Erkennt ein einzelnes Produkt auf einem Foto (Name, Menge, MHD). */
interface ProduktErkennung {
    suspend fun erkennen(foto: Bitmap): ProduktErgebnis
}

class GeminiProduktErkennung : ProduktErkennung {
    override suspend fun erkennen(foto: Bitmap): ProduktErgebnis =
        ProduktParser.parse(Gemini.fotoFragen(foto, ProduktPrompt.text))
}

/**
 * Fragt Gemini mit einem Foto. Das kostenlose Kontingent ist knapp, deshalb
 * wird sparsam wiederholt: bei Überlastung genau ein zweiter Versuch, danach
 * (oder sofort, wenn das Kontingent aufgebraucht ist) einmal das Ersatzmodell,
 * das ein eigenes Kontingent hat.
 */
private object Gemini {
    // Kostenloses Kontingent (Stand 12/2026): 3.5 Flash-Lite 15 pro Minute / 500 pro Tag,
    // 3.8 Flash nur 5 pro Minute / 20 pro Tag. Deshalb Flash-Lite zuerst.
    private const val HAUPTMODELL = "gemini-3.5-flash-lite"
    private const val ERSATZMODELL = "gemini-3.8-flash"
    private const val PAUSE_MS = 3_000L

    private val modelle = mutableMapOf<String, GenerativeModel>()

    private fun modell(name: String) = modelle.getOrPut(name) {
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = name,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                temperature = 0f
            },
        )
    }

    suspend fun fotoFragen(foto: Bitmap, anweisung: String): String {
        val anfrage = content {
            image(foto)
            text(anweisung)
        }
        val ersterFehler = try {
            return antwort(HAUPTMODELL, anfrage)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            e
        }
        val kontingentWeg = KiFehler.istKontingent(ersterFehler)
        if (!kontingentWeg && !KiFehler.istUeberlastet(ersterFehler)) throw ersterFehler

        if (!kontingentWeg) {
            delay(PAUSE_MS)
            try {
                return antwort(HAUPTMODELL, anfrage)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (!KiFehler.istUeberlastet(e) && !KiFehler.istKontingent(e)) throw e
            }
        }
        // Ersatzmodell. Klappt auch das nicht, zeigen wir den ursprünglichen Fehler.
        return try {
            antwort(ERSATZMODELL, anfrage)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw ersterFehler
        }
    }

    private suspend fun antwort(modellName: String, anfrage: Content): String =
        modell(modellName).generateContent(anfrage).text
            ?: throw IllegalArgumentException("Leere Antwort")
}

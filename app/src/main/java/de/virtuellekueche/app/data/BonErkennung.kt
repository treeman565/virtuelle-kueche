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
 * Fragt Gemini mit einem Foto. Ist das Modell gerade überlastet, wird es nach
 * einer kurzen Pause erneut versucht und zuletzt ein leichteres Modell genutzt.
 */
private object Gemini {
    private const val HAUPTMODELL = "gemini-3.8-flash"
    private const val ERSATZMODELL = "gemini-3.8-flash-lite"
    private val pausenMs = listOf(2_000L, 5_000L)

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
        var letzterFehler: Exception? = null
        for (versuch in 0..pausenMs.size) {
            try {
                return antwort(HAUPTMODELL, anfrage)
            } catch (e: Exception) {
                if (e is CancellationException || !KiFehler.istUeberlastet(e)) throw e
                letzterFehler = e
                if (versuch < pausenMs.size) delay(pausenMs[versuch])
            }
        }
        // Letzter Versuch mit dem leichteren Modell. Klappt auch das nicht,
        // zeigen wir den ursprünglichen Überlastungsfehler an.
        return try {
            antwort(ERSATZMODELL, anfrage)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw letzterFehler ?: e
        }
    }

    private suspend fun antwort(modellName: String, anfrage: Content): String =
        modell(modellName).generateContent(anfrage).text
            ?: throw IllegalArgumentException("Leere Antwort")
}

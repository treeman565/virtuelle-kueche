package de.virtuellekueche.app.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import de.virtuellekueche.app.data.model.BonZuordnung
import de.virtuellekueche.app.data.model.GemerktesProdukt
import de.virtuellekueche.app.data.model.Kassenbon
import de.virtuellekueche.app.data.model.Lagerort
import de.virtuellekueche.app.data.model.Lebensmittel
import de.virtuellekueche.app.data.model.LebensmittelStatus
import de.virtuellekueche.app.domain.BonSchluessel
import de.virtuellekueche.app.domain.LagerortArt
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * Lebensmittel und Lagerorte des angemeldeten Benutzers.
 *
 * Schreibvorgänge werden nicht abgewartet: Firestore speichert sie sofort im
 * lokalen Cache und synchronisiert, sobald Netz da ist. So funktioniert die
 * App auch im Supermarkt ohne Empfang.
 */
class VorratRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
) {
    private val uid: String
        get() = auth.currentUser?.uid ?: error("Nicht angemeldet")

    private fun user() = db.collection("users").document(uid)
    private fun lagerorte() = user().collection("lagerorte")
    private fun lebensmittel() = user().collection("lebensmittel")
    private fun kassenbons() = user().collection("kassenbons")
    private fun produkte() = user().collection("produkte")
    private fun bonZuordnungen() = user().collection("bonZuordnungen")

    fun lagerorteFlow(): Flow<List<Lagerort>> = callbackFlow {
        val reg = lagerorte().orderBy("reihenfolge").addSnapshotListener { snap, err ->
            if (err != null) { close(err); return@addSnapshotListener }
            val liste = snap?.documents.orEmpty().mapNotNull { d ->
                d.toObject(Lagerort::class.java)?.copy(id = d.id)
            }
            trySend(liste)
        }
        awaitClose { reg.remove() }
    }

    /** Nur vorrätige Lebensmittel, sortiert nach Verfallsdatum. */
    fun vorratFlow(): Flow<List<Lebensmittel>> = callbackFlow {
        val reg = lebensmittel()
            .whereEqualTo("status", LebensmittelStatus.VORRAETIG.name)
            .addSnapshotListener { snap, err ->
                if (err != null) { close(err); return@addSnapshotListener }
                val liste = snap?.documents.orEmpty().mapNotNull { d ->
                    d.toObject(Lebensmittel::class.java)?.copy(id = d.id)
                }.sortedWith(compareBy(nullsLast()) { it.verfallsdatum })
                trySend(liste)
            }
        awaitClose { reg.remove() }
    }

    /**
     * Legt fehlende Standard-Lagerorte an: beim ersten Start alle, bei älteren
     * Konten nur die später dazugekommenen. Vorhandene bleiben unverändert.
     */
    fun standardLagerorteErgaenzen(vorhandene: List<Lagerort>) {
        val ids = vorhandene.map { it.id }.toSet()
        val fehlend = STANDARD_LAGERORTE.withIndex().filter { it.value.id !in ids }
        if (fehlend.isEmpty()) return
        val batch = db.batch()
        fehlend.forEach { (i, ort) -> batch.set(lagerorte().document(ort.id), ort.copy(reihenfolge = i)) }
        batch.commit()
    }

    fun lagerortAnlegen(name: String, reihenfolge: Int) {
        val ref = lagerorte().document()
        ref.set(Lagerort(ref.id, name.trim(), standard = false, art = LagerortArt.SONSTIGE, reihenfolge = reihenfolge))
    }

    fun speichern(lm: Lebensmittel) {
        val ref = if (lm.id.isEmpty()) lebensmittel().document() else lebensmittel().document(lm.id)
        ref.set(lm.copy(id = ref.id))
        lm.ean?.let { produkte().document(it).set(GemerktesProdukt(it, lm.name, lm.lagerortId)) }
    }

    /** Selbst gescanntes Produkt zu einem Barcode, auch offline aus dem Cache. */
    suspend fun produktLaden(ean: String): GemerktesProdukt? =
        runCatching { produkte().document(ean).get().await().toObject(GemerktesProdukt::class.java) }.getOrNull()

    /** Alle gelernten Bonzeilen, Schlüssel ist [BonSchluessel.von]. */
    suspend fun bonZuordnungenLaden(): Map<String, BonZuordnung> =
        runCatching {
            bonZuordnungen().get().await().documents.mapNotNull { d ->
                d.toObject(BonZuordnung::class.java)?.let { d.id to it }
            }.toMap()
        }.getOrDefault(emptyMap())

    fun mengeSetzen(id: String, menge: Double) {
        if (menge <= 0.0) {
            statusSetzen(id, LebensmittelStatus.VERBRAUCHT)
        } else {
            lebensmittel().document(id).update("menge", menge)
        }
    }

    fun statusSetzen(id: String, status: LebensmittelStatus) {
        lebensmittel().document(id).update(
            mapOf("status" to status.name, "statusGeaendert" to System.currentTimeMillis()),
        )
    }

    fun loeschen(id: String) {
        lebensmittel().document(id).delete()
    }

    /**
     * Speichert einen Kassenbon und legt die übernommenen Lebensmittel in einem
     * Rutsch an. [uebernehmen] enthält pro Bonzeile das Lebensmittel oder null.
     */
    fun kassenbonSpeichern(bon: Kassenbon, uebernehmen: List<Lebensmittel?>, merken: List<BonZuordnung> = emptyList()) {
        require(bon.positionen.size == uebernehmen.size)
        val bonRef = kassenbons().document()
        val batch = db.batch()
        val positionen = bon.positionen.mapIndexed { i, pos ->
            val lm = uebernehmen[i] ?: return@mapIndexed pos.copy(lebensmittelId = null)
            val ref = lebensmittel().document()
            batch.set(ref, lm.copy(id = ref.id, kassenbonId = bonRef.id))
            pos.copy(lebensmittelId = ref.id)
        }
        batch.set(bonRef, bon.copy(id = bonRef.id, positionen = positionen, erfasstAm = System.currentTimeMillis()))
        merken.forEach { z ->
            batch.set(bonZuordnungen().document(BonSchluessel.von(z.bonText)), z)
            z.ean?.let { batch.set(produkte().document(it), GemerktesProdukt(it, z.name, z.lagerortId)) }
        }
        batch.commit()
    }

    companion object {
        val STANDARD_LAGERORTE = listOf(
            Lagerort("kuehlschrank", "Kühlschrank", standard = true, art = LagerortArt.KUEHLSCHRANK),
            Lagerort("vorratsschrank", "Vorratsschrank", standard = true, art = LagerortArt.VORRATSSCHRANK),
            Lagerort("tiefkuehler", "Tiefkühler", standard = true, art = LagerortArt.TIEFKUEHLER),
            Lagerort("suessigkeiten", "Süßigkeitenschrank", standard = true, art = LagerortArt.SUESSIGKEITEN),
            Lagerort("sonstiges", "Sonstiges", standard = true, art = LagerortArt.HAUSHALT),
        )
    }
}

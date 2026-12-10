package de.nico.autovideo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Diagnose über den ELM327 (Bluetooth) mit UDS auf CAN, wie bei VCDS/OBDeleven.
 * Diese Stufe kann nur LESEN (Steuergeräte suchen, Fehlerspeicher, Teilenummern, Kennungen)
 * und den Fehlerspeicher löschen. Codieren/Anpassen ist bewusst noch nicht eingebaut.
 */
object Uds {
    class Module(val name: String, val req: Int, val resp: Int, var info: String = "")

    class Resp(val data: ByteArray?, val nrc: Int?, val raw: String) {
        val ok: Boolean get() = data != null
    }

    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var socket: BluetoothSocket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    private var curReq = -1
    private var curFc = false

    @Volatile var connected = false
        private set
    @Volatile var adapter = ""
        private set

    /** Bekannte Diagnoseadressen (VW/Seat MQB). Alles andere heißt "Steuergerät 0x…". */
    private val NAMES = mapOf(
        0x7E0 to "Motor",
        0x7E1 to "Getriebe",
        0x710 to "Gateway (Diagnose-Schnittstelle)",
        0x70E to "Zentralelektrik",
        0x712 to "Lenkung",
        0x713 to "ABS / ESP",
        0x714 to "Kombiinstrument",
        0x715 to "Airbag",
        0x773 to "Infotainment / Radio (5F)"
    )

    fun nameOf(req: Int) = NAMES[req] ?: "Steuergerät 0x%03X".format(req)

    // ---------- Verbindung ----------

    @SuppressLint("MissingPermission")
    @Synchronized
    fun connect(device: BluetoothDevice): String? {
        close()
        try {
            try { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() } catch (e: Exception) { }
            val s = device.createRfcommSocketToServiceRecord(SPP)
            s.connect()
            socket = s
            inp = s.inputStream
            out = s.outputStream
            send("ATZ", 3000)
            for (c in listOf("ATE0", "ATL0", "ATH1", "ATS1", "ATCAF1", "ATAT0", "ATSP6")) send(c, 1500)
            adapter = send("ATI", 1500).replace("\r", " ").replace("\n", " ").replace(">", "").trim()
            curReq = -1
            connected = true
            return null
        } catch (e: Exception) {
            close()
            return e.message ?: "Verbindung fehlgeschlagen"
        }
    }

    @Synchronized
    fun close() {
        connected = false
        try { inp?.close() } catch (e: Exception) { }
        try { out?.close() } catch (e: Exception) { }
        try { socket?.close() } catch (e: Exception) { }
        inp = null
        out = null
        socket = null
        curReq = -1
    }

    /** Schickt einen Befehl an den ELM und wartet auf das ">"-Zeichen. */
    private fun send(cmd: String, timeoutMs: Long): String {
        val o = out ?: throw IllegalStateException("Nicht verbunden")
        val i = inp ?: throw IllegalStateException("Nicht verbunden")
        while (i.available() > 0) i.read() // Reste verwerfen
        o.write((cmd + "\r").toByteArray())
        o.flush()
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (i.available() > 0) {
                val b = i.read()
                if (b < 0) throw IllegalStateException("Verbindung getrennt")
                if (b == '>'.code) break
                sb.append(b.toChar())
            } else {
                Thread.sleep(4)
            }
        }
        return sb.toString()
    }

    private fun setTimeout(hex: String) {
        send("ATST $hex", 800)
    }

    private fun select(req: Int, resp: Int, fc: Boolean) {
        if (req == curReq && (!fc || curFc)) return
        val rq = "%03X".format(req)
        val rs = "%03X".format(resp)
        send("ATSH $rq", 800)
        send("ATCRA $rs", 800)
        if (fc) {
            send("ATFCSH $rq", 800)
            send("ATFCSD 300000", 800)
            send("ATFCSM1", 800)
        }
        curReq = req
        curFc = fc
    }

    // ---------- Anfrage / Antwort ----------

    @Synchronized
    fun request(req: Int, resp: Int, vararg bytes: Int, fc: Boolean = true): Resp {
        select(req, resp, fc)
        val cmd = bytes.joinToString("") { "%02X".format(it) }
        val raw = send(cmd, 5000)
        return parse(raw, bytes[0], resp)
    }

    private fun isHex(s: String) = s.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

    /** Setzt die CAN-Zeilen des ELM (mit Kopfzeile) zu UDS-Nachrichten zusammen (ISO-TP). */
    fun parse(raw: String, svc: Int, resp: Int): Resp {
        val id = "%03X".format(resp)
        val msgs = ArrayList<ByteArray>()
        var buf: ByteArrayOutputStream? = null
        var total = 0
        for (line in raw.split('\r', '\n')) {
            val tok = line.trim().split(' ').filter { it.isNotEmpty() }
            if (tok.size < 2 || !tok[0].equals(id, ignoreCase = true) || !tok.all { isHex(it) }) continue
            val b = tok.drop(1).map { it.toInt(16) }
            when (b[0] shr 4) {
                0 -> {
                    val len = b[0] and 15
                    if (len > 0 && b.size >= 1 + len) msgs.add(ByteArray(len) { b[1 + it].toByte() })
                }
                1 -> {
                    if (b.size >= 2) {
                        total = ((b[0] and 15) shl 8) or b[1]
                        val nb = ByteArrayOutputStream()
                        for (k in 2 until b.size) nb.write(b[k])
                        buf = nb
                    }
                }
                2 -> {
                    val cur = buf
                    if (cur != null) {
                        for (k in 1 until b.size) cur.write(b[k])
                        if (cur.size() >= total) {
                            msgs.add(cur.toByteArray().copyOf(total))
                            buf = null
                        }
                    }
                }
            }
        }
        var pending = false
        for (m in msgs) {
            if (m.size >= 3 && (m[0].toInt() and 0xFF) == 0x7F && (m[1].toInt() and 0xFF) == svc) {
                val nrc = m[2].toInt() and 0xFF
                if (nrc == 0x78) {
                    pending = true
                    continue
                }
                return Resp(null, nrc, raw)
            }
            if (m.isNotEmpty() && (m[0].toInt() and 0xFF) == svc + 0x40) return Resp(m, null, raw)
        }
        return Resp(null, if (pending) 0x78 else null, raw)
    }

    fun nrcText(n: Int?): String = when (n) {
        null -> "keine Antwort"
        0x10 -> "abgelehnt"
        0x11 -> "Dienst nicht unterstützt"
        0x12 -> "Unterfunktion nicht unterstützt"
        0x13 -> "falsche Länge"
        0x22 -> "Bedingungen nicht erfüllt"
        0x31 -> "Wert nicht vorhanden"
        0x33 -> "Sicherheitszugriff nötig"
        0x35 -> "falscher Schlüssel"
        0x78 -> "Steuergerät antwortet verzögert"
        0x7E -> "in dieser Sitzung nicht möglich"
        0x7F -> "in dieser Sitzung nicht möglich"
        else -> "Fehlercode 0x%02X".format(n)
    }

    // ---------- Suche ----------

    /** Fragt alle üblichen Diagnoseadressen ab (TesterPresent) und liest bei Treffern die Kennung. */
    fun scan(progress: (String) -> Unit): List<Module> {
        val found = ArrayList<Module>()
        val cands = (0x700..0x77F).map { it to it + 0x6A } + (0x7E0..0x7E7).map { it to it + 8 }
        setTimeout("20")
        for ((i, c) in cands.withIndex()) {
            val (rq, rs) = c
            if (i % 8 == 0) progress("Suche … ${i * 100 / cands.size} %")
            val r = request(rq, rs, 0x3E, 0x00, fc = false)
            if (r.ok || r.nrc != null) found.add(Module(nameOf(rq), rq, rs))
        }
        setTimeout("40")
        for (m in found) {
            progress("Lese Kennung von ${m.name} …")
            val odx = readDid(m, 0xF19E)
            val part = readDid(m, 0xF187)
            m.info = listOfNotNull(odx, part).joinToString("  ·  ")
        }
        setTimeout("FF")
        return found
    }

    // ---------- Kennungen ----------

    val DIDS = listOf(
        0xF190 to "Fahrgestellnummer",
        0xF187 to "Teilenummer",
        0xF189 to "Software-Version",
        0xF191 to "Hardware-Nummer",
        0xF18C to "Seriennummer",
        0xF19E to "Kennung (ODX)"
    )

    fun readDid(m: Module, did: Int): String? {
        val r = request(m.req, m.resp, 0x22, did shr 8, did and 0xFF)
        val d = r.data ?: return null
        if (d.size < 4) return null
        return formatValue(d.copyOfRange(3, d.size))
    }

    fun formatValue(b: ByteArray): String {
        val trimmed = b.dropLastWhile { it.toInt() == 0 || it.toInt() == 0x20 }
        val text = trimmed.all { (it.toInt() and 0xFF) in 0x20..0x7E }
        return if (text && trimmed.isNotEmpty()) String(trimmed.toByteArray(), Charsets.ISO_8859_1).trim()
        else b.joinToString(" ") { "%02X".format(it) }
    }

    // ---------- Fehlerspeicher ----------

    private val DESC = mapOf(
        "P0016" to "Kurbelwelle/Nockenwelle Position unplausibel",
        "P0087" to "Kraftstoff-Raildruck zu niedrig",
        "P0101" to "Luftmassenmesser: Messbereich",
        "P0106" to "Ladedruck/Saugrohrdruck: Messbereich",
        "P0171" to "Gemisch zu mager (Bank 1)",
        "P0172" to "Gemisch zu fett (Bank 1)",
        "P0234" to "Ladedruck zu hoch",
        "P0299" to "Ladedruck zu niedrig",
        "P0300" to "Zündaussetzer (mehrere Zylinder)",
        "P0301" to "Zündaussetzer Zylinder 1",
        "P0302" to "Zündaussetzer Zylinder 2",
        "P0303" to "Zündaussetzer Zylinder 3",
        "P0304" to "Zündaussetzer Zylinder 4",
        "P0325" to "Klopfsensor 1: Fehler",
        "P0335" to "Kurbelwellensensor: Fehler",
        "P0340" to "Nockenwellensensor: Fehler",
        "P0420" to "Katalysator Wirkungsgrad zu niedrig",
        "P0447" to "Tankentlüftung: Leitung unterbrochen",
        "P0507" to "Leerlaufdrehzahl zu hoch",
        "P0562" to "Bordnetzspannung zu niedrig",
        "P0563" to "Bordnetzspannung zu hoch",
        "P0605" to "Steuergerät: Speicherfehler",
        "U0100" to "Kommunikation mit Motorsteuergerät verloren",
        "U0121" to "Kommunikation mit ABS-Steuergerät verloren",
        "U0155" to "Kommunikation mit Kombiinstrument verloren"
    )

    /** Dreibyte-Fehlercode als SAE-Code (P0300, U0100 …), z. B. 03 00 → P0300. */
    fun sae(b0: Int, b1: Int): String {
        val letter = when ((b0 shr 6) and 3) { 0 -> 'P'; 1 -> 'C'; 2 -> 'B'; else -> 'U' }
        return "%c%d%X%02X".format(letter, (b0 shr 4) and 3, b0 and 15, b1)
    }

    /** Antwort auf 19 02 FF → lesbare Zeilen. */
    fun decodeDtcs(d: ByteArray): List<String> {
        val out = ArrayList<String>()
        var i = 3
        while (i + 3 < d.size) {
            val b0 = d[i].toInt() and 0xFF
            val b1 = d[i + 1].toInt() and 0xFF
            val b2 = d[i + 2].toInt() and 0xFF
            val st = d[i + 3].toInt() and 0xFF
            val code = sae(b0, b1)
            val flags = ArrayList<String>()
            flags.add(if (st and 0x01 != 0) "aktiv" else "gespeichert")
            if (st and 0x08 != 0) flags.add("bestätigt")
            if (st and 0x04 != 0) flags.add("ausstehend")
            if (st and 0x80 != 0) flags.add("Warnlampe")
            val desc = DESC[code]?.let { "\n    $it" } ?: ""
            val rawHex = "%02X%02X%02X".format(b0, b1, b2)
            out.add(code + "-" + "%02X".format(b2) + "   [" + rawHex + "]   " + flags.joinToString(", ") + desc)
            i += 4
        }
        return out
    }
}

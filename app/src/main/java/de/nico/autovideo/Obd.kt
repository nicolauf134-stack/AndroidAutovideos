package de.nico.autovideo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Liest Fahrzeugdaten über einen Bluetooth-OBD2-Adapter (ELM327).
 * Nur Lesen – es wird nichts am Auto verändert.
 * Drehzahl und Tempo werden bei jedem Durchgang gelesen (schnell, z. B. für den
 * Schaltblitz und 0–100), die übrigen Werte reihum.
 */
object Obd {
    interface Listener {
        fun onData(d: Data)
        fun onStatus(s: String)
    }

    data class Data(
        var rpm: Int? = null,
        var speed: Int? = null,
        var coolant: Int? = null,
        var load: Int? = null,
        var intakeTemp: Int? = null,
        var throttle: Int? = null,
        var mapKpa: Int? = null,
        var voltage: String? = null,
        var oilTemp: Int? = null,
        var volt: Float? = null,
        var time: Long = 0L
    )

    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private var socket: BluetoothSocket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var listener: Listener? = null
    private val data = Data()
    private val noData = HashMap<String, Int>()
    @Volatile private var oilDid = 0
    @Volatile private var oilF = 0

    val isConnected: Boolean get() = running

    fun adapterOff(): Boolean {
        val a = BluetoothAdapter.getDefaultAdapter() ?: return true
        return !a.isEnabled
    }

    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<BluetoothDevice> {
        return try {
            val a = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
            if (!a.isEnabled) return emptyList()
            a.bondedDevices?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Der zuletzt verbundene Adapter, falls noch gekoppelt. */
    fun lastDevice(context: Context): BluetoothDevice? {
        val addr = context.getSharedPreferences("obd", Context.MODE_PRIVATE).getString("last", null)
            ?: return null
        return pairedDevices(context).firstOrNull { it.address == addr }
    }

    @SuppressLint("MissingPermission")
    fun connect(context: Context, device: BluetoothDevice, l: Listener) {
        disconnect()
        context.getSharedPreferences("obd", Context.MODE_PRIVATE).edit()
            .putString("last", device.address).apply()
        listener = l
        running = true
        context.getSharedPreferences("obd", Context.MODE_PRIVATE).let {
            oilDid = it.getInt("oilDid", 0)
            oilF = it.getInt("oilF", 0)
        }
        l.onStatus("Verbinde …")
        val t = Thread {
            try {
                try { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() } catch (e: Exception) {}
                val s = device.createRfcommSocketToServiceRecord(SPP)
                socket = s
                s.connect()
                inp = s.inputStream
                out = s.outputStream
                l.onStatus("Verbunden, starte …")
                initElm()
                l.onStatus("Verbunden")
                loop()
            } catch (e: Exception) {
                l.onStatus("Keine Verbindung: ${e.message ?: "Fehler"}")
                closeQuiet()
                running = false
            }
        }
        thread = t
        t.start()
    }

    fun disconnect() {
        running = false
        try { thread?.interrupt() } catch (e: Exception) {}
        thread = null
        closeQuiet()
        listener = null
    }

    private fun closeQuiet() {
        try { inp?.close() } catch (e: Exception) {}
        try { out?.close() } catch (e: Exception) {}
        try { socket?.close() } catch (e: Exception) {}
        inp = null
        out = null
        socket = null
    }

    private fun initElm() {
        // ATS1 (Leerzeichen an) hilft beim Zerlegen der Antworten
        for (cmd in listOf("ATZ", "ATE0", "ATL0", "ATH0", "ATS1", "ATSP0")) {
            send(cmd)
            Thread.sleep(120)
        }
    }

    /** Ein Wert, der dreimal hintereinander keine Antwort brachte, wird nicht mehr abgefragt. */
    private fun supported(p: String) = (noData[p] ?: 0) < 3

    private fun loop() {
        noData.clear()
        val slow = if (oilDid > 0) listOf("05", "0B", "04", "0F", "5C", "RV", "0B", "OIL", "0B")
            else listOf("05", "0B", "04", "0F", "5C", "RV", "0B")
        var n = 0
        while (running) {
            try {
                pid("0C")?.let { if (it.size >= 2) data.rpm = ((it[0] * 256) + it[1]) / 4 }
                pid("0D")?.let { if (it.isNotEmpty()) data.speed = it[0] }
                if (n % 2 == 0) pid("11")?.let { if (it.isNotEmpty()) data.throttle = it[0] * 100 / 255 }
                val s = slow[n % slow.size]
                if (supported(s)) {
                    when (s) {
                        "05" -> pid("05")?.let { if (it.isNotEmpty()) data.coolant = it[0] - 40 }
                        "0B" -> pid("0B")?.let { if (it.isNotEmpty()) data.mapKpa = it[0] }
                        "04" -> pid("04")?.let { if (it.isNotEmpty()) data.load = it[0] * 100 / 255 }
                        "0F" -> pid("0F")?.let { if (it.isNotEmpty()) data.intakeTemp = it[0] - 40 }
                        "5C" -> pid("5C")?.let { if (it.isNotEmpty()) data.oilTemp = it[0] - 40 }
                        "OIL" -> readOil()?.let { data.oilTemp = it }
                        "RV" -> {
                            val v = readVoltage()
                            data.voltage = v?.let { "$it V" }
                            data.volt = v?.toFloatOrNull()
                        }
                    }
                }
                n++
                data.time = System.currentTimeMillis()
                listener?.onData(data.copy())
                Thread.sleep(20)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                listener?.onStatus("Verbindung verloren")
                break
            }
        }
        closeQuiet()
        running = false
    }

    /** Öltemperatur über eine herstellerspezifische Kennung (Motorsteuergerät 0x7E0), von OilSearch gefunden. */
    private fun readOil(): Int? {
        val hi = (oilDid shr 8) and 0xFF
        val lo = oilDid and 0xFF
        send("ATSH 7E0")
        val resp = send("22%02X%02X".format(hi, lo))
        send("ATSH 7DF")
        val t = tokenize(resp)
        val i = findSeq(t, "62", "%02X".format(hi))
        if (i < 0 || i + 2 >= t.size || t[i + 2] != "%02X".format(lo)) {
            noData["OIL"] = (noData["OIL"] ?: 0) + 1
            return null
        }
        noData["OIL"] = 0
        val b = t.drop(i + 3).mapNotNull { it.toIntOrNull(16) }.toIntArray()
        return OilFormulas.apply(oilF, b)?.toInt()
    }

    private fun readVoltage(): String? {
        val r = send("ATRV").replace("\r", " ").replace(">", " ").trim()
        val m = Regex("([0-9]+\\.[0-9]+)").find(r) ?: return null
        return m.groupValues[1]
    }

    private fun pid(pidHex: String): IntArray? {
        val resp = send("01$pidHex")
        val tokens = tokenize(resp)
        val idx = findSeq(tokens, "41", pidHex.uppercase())
        if (idx < 0) {
            noData[pidHex] = (noData[pidHex] ?: 0) + 1
            return null
        }
        noData[pidHex] = 0
        val rest = tokens.drop(idx + 2)
        if (rest.isEmpty()) return null
        return rest.mapNotNull { it.toIntOrNull(16) }.toIntArray()
    }

    fun readDtcs(cb: (List<String>) -> Unit) {
        Thread {
            val list = ArrayList<String>()
            try {
                val tokens = tokenize(send("03"))
                val idx = findSeq1(tokens, "43")
                if (idx >= 0) {
                    var i = idx + 1
                    while (i + 1 < tokens.size) {
                        val b1 = tokens[i].toIntOrNull(16) ?: break
                        val b2 = tokens[i + 1].toIntOrNull(16) ?: break
                        if (b1 != 0 || b2 != 0) list.add(decodeDtc(b1, b2))
                        i += 2
                    }
                }
            } catch (e: Exception) {}
            cb(list)
        }.start()
    }

    private fun decodeDtc(b1: Int, b2: Int): String {
        val letters = charArrayOf('P', 'C', 'B', 'U')
        val l = letters[(b1 shr 6) and 0x3]
        val d1 = (b1 shr 4) and 0x3
        val d2 = b1 and 0xF
        val d3 = (b2 shr 4) and 0xF
        val d4 = b2 and 0xF
        return "%c%d%X%X%X".format(l, d1, d2, d3, d4)
    }

    private fun tokenize(s: String): List<String> =
        s.replace("\r", " ").replace("\n", " ").replace(">", " ")
            .trim().split(Regex("\\s+"))
            .filter { it.length == 2 && it.all { c -> c.isDigit() || c in 'A'..'F' || c in 'a'..'f' } }
            .map { it.uppercase() }

    private fun findSeq(tokens: List<String>, a: String, b: String): Int {
        for (i in 0 until tokens.size - 1) if (tokens[i] == a && tokens[i + 1] == b) return i
        return -1
    }

    private fun findSeq1(tokens: List<String>, a: String): Int {
        for (i in tokens.indices) if (tokens[i] == a) return i
        return -1
    }

    @Synchronized
    private fun send(cmd: String): String {
        val o = out ?: return ""
        val i = inp ?: return ""
        o.write((cmd + "\r").toByteArray())
        o.flush()
        val sb = StringBuilder()
        val buf = ByteArray(128)
        val deadline = System.currentTimeMillis() + 2500
        while (System.currentTimeMillis() < deadline) {
            if (i.available() > 0) {
                val n = i.read(buf)
                if (n > 0) {
                    sb.append(String(buf, 0, n))
                    if (sb.contains('>')) break
                }
            } else {
                Thread.sleep(5)
            }
        }
        return sb.toString()
    }
}

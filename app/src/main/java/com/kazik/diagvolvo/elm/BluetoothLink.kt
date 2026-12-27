package com.kazik.diagvolvo.elm

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID

/** ELM327 po klasycznym Bluetooth (SPP). Adaptery wyłącznie BLE nie są obsługiwane. */
@SuppressLint("MissingPermission")
class BluetoothLink(device: BluetoothDevice) : ElmLink {

    private val socket: BluetoothSocket = open(device)
    private val input = socket.inputStream
    private val output = socket.outputStream
    override val name: String = device.name ?: device.address

    override fun command(cmd: String, timeoutMs: Long): List<String> {
        send(cmd)
        val sb = StringBuilder()
        if (readUntilPrompt(sb, timeoutMs)) return lines(sb)
        throw IOException("Adapter nie odpowiedział na $cmd")
    }

    override fun monitor(durationMs: Long): List<String> {
        send("ATMA")
        val sb = StringBuilder()
        if (!readUntilPrompt(sb, durationMs)) {
            output.write('\r'.code) // dowolny znak przerywa nasłuch
            output.flush()
            if (!readUntilPrompt(sb, 3_000)) throw IOException("Adapter nie zakończył nasłuchu")
        }
        return lines(sb)
    }

    private fun send(cmd: String) {
        // Resztki po poprzedniej komendzie nie mogą trafić do tej odpowiedzi.
        while (input.available() > 0) input.read(ByteArray(input.available()))
        output.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun lines(sb: StringBuilder) = sb.toString().replace(">", "").split('\r', '\n')
        .map { it.trim() }.filter { it.isNotEmpty() }

    private fun readUntilPrompt(sb: StringBuilder, timeoutMs: Long): Boolean {
        val buf = ByteArray(1024)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (input.available() == 0) {
                Thread.sleep(5)
                continue
            }
            val n = input.read(buf)
            if (n < 0) throw IOException("Adapter zamknął połączenie")
            // Część klonów dorzuca bajty 0x00 - należy je ignorować.
            for (i in 0 until n) if (buf[i].toInt() != 0) sb.append(buf[i].toInt().toChar())
            if (sb.contains('>')) return true
        }
        return false
    }

    override fun close() {
        try { socket.close() } catch (_: IOException) {}
    }

    private companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        fun open(device: BluetoothDevice): BluetoothSocket {
            val first = device.createRfcommSocketToServiceRecord(SPP)
            try {
                first.connect()
                return first
            } catch (e: IOException) {
                try { first.close() } catch (_: IOException) {}
            }
            // Wiele klonów ELM327 nie ogłasza usługi SPP - łączymy się wprost z kanałem 1.
            val second = device.javaClass
                .getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                .invoke(device, 1) as BluetoothSocket
            try {
                second.connect()
            } catch (e: IOException) {
                try { second.close() } catch (_: IOException) {}
                throw IOException("Brak połączenia z adapterem - sprawdź zasilanie i parowanie", e)
            }
            return second
        }
    }
}

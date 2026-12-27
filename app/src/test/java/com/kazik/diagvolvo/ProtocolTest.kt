package com.kazik.diagvolvo

import com.kazik.diagvolvo.elm.*
import com.kazik.diagvolvo.obd.*
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    private fun car(kind: SimulatorLink.Kind = SimulatorLink.Kind.OBDLINK) =
        Vehicle(DiagSession(SimulatorLink(kind, 0)).apply { open() })
    private fun ecu(tx: Int) = (Vehicle.MODULES + EcuModule("X", "", tx, Bus.HS)).first { it.tx == tx }
    private fun Vehicle.scan(full: Boolean = false) = scanList(full).filter { ping(it) }.map { it.name }

    /** Adapter z zapisanymi odpowiedziami. */
    private class Script(private val answers: Map<String, List<String>>) : ElmLink {
        override val name = "test"
        override fun command(cmd: String, timeoutMs: Long) =
            if (cmd.startsWith("AT")) listOf("OK") else answers[cmd] ?: listOf("NO DATA")
        override fun monitor(durationMs: Long) = emptyList<String>()
        override fun close() {}
    }
    private fun scripted(vararg a: Pair<String, List<String>>) =
        Vehicle(DiagSession(Script(mapOf(*a))).apply { open() })

    /** Adapter zapisujący komendy: [sti] to odpowiedź na STI, [heard] to wynik nasłuchu. */
    private class Recorder(
        val sti: String, val stp53: String, val heard: List<String>, val stpr: String = "?"
    ) : ElmLink {
        val sent = mutableListOf<String>()
        override val name = "test"
        override fun command(cmd: String, timeoutMs: Long): List<String> {
            sent += cmd
            return listOf(when (cmd) { "STI" -> sti; "STP53" -> stp53; "STPR" -> stpr; else -> "OK" })
        }
        override fun monitor(durationMs: Long): List<String> { sent += "ATMA"; return heard }
        override fun close() {}
    }
    private val traffic = List(4) { "12$it 00 11 22" }

    @Test fun obdLinkSwitchesItself() {
        val r = Recorder("STN2255 v5.10.3", "OK", traffic)
        val s = DiagSession(r).apply { open() }
        assertTrue(s.autoSwitch)
        assertEquals("STP33", r.sent.last { it.startsWith("STP") })
        s.selectBus(Bus.MS)
        assertEquals(Bus.MS, s.bus)
        assertEquals("STP53", r.sent.last { it.startsWith("STP") })
    }

    @Test fun obdLinkReturnsToHsWhenMsIsSilent() {
        val r = Recorder("STN2255 v5.10.3", "OK", emptyList())
        val s = DiagSession(r).apply { open() }
        assertThrows(BusError::class.java) { s.selectBus(Bus.MS) }
        assertEquals(Bus.HS, s.bus)
        assertEquals("STP33", r.sent.last { it.startsWith("STP") })
    }

    @Test fun plainElmNeverTransmitsOnWrongBus() {
        for (heard in listOf(emptyList(), listOf("CAN ERROR"), List(9) { "12$it 00 <RX ERROR" })) {
            val r = Recorder("?", "?", heard)
            val s = DiagSession(r).apply { open() }
            assertFalse(s.autoSwitch)
            assertThrows(BusError::class.java) { s.selectBus(Bus.MS) }
            assertTrue(r.sent.all { it.startsWith("AT") || it.startsWith("ST") })
        }
    }

    @Test fun manualSwitchWorksWhenTrafficIsHeard() {
        val r = Recorder("?", "?", traffic)
        val s = DiagSession(r).apply { open(); selectBus(Bus.MS) }
        assertEquals(Bus.MS, s.bus)
        assertTrue("ATSPB" in r.sent)
    }

    @Test fun vgateWithoutStnNameIsDetected() {
        val s = DiagSession(Recorder("MIC3313 v2.2", "OK", traffic, "53")).apply { open() }
        assertTrue(s.autoSwitch)
        s.selectBus(Bus.MS)
        assertEquals(Bus.MS, s.bus)
    }

    @Test fun cloneAnsweringOkToEverythingIsNotTrusted() {
        val r = Recorder("OK", "OK", traffic, "OK")
        assertFalse(DiagSession(r).apply { open() }.autoSwitch)
        assertEquals("ATSP6", r.sent.last { it.startsWith("ATSP") || it == "STP33" })
    }

    @Test fun obdLinkWithoutMsCan() {
        assertFalse(DiagSession(Recorder("STN1155 v5.6.5", "?", traffic)).apply { open() }.autoSwitch)
    }

    @Test fun multiFrameVin() {
        val v = scripted("0902" to listOf(
            "7E8 10 14 49 02 01 59 56 31", "7E8 21 41 53 37 31 38 38 38",
            "7E8 22 31 30 35 36 37 38 39"))
        assertEquals("YV1AS718881056789", v.vin())
    }

    @Test fun lostFrameIsNotReturnedAsData() {
        assertTrue(ElmFrames.messages(listOf(
            "7E8 10 14 49 02 01 59 56 31", "7E8 22 31 30 35 36 37 38 39"), 0x7E8).isEmpty())
    }

    @Test fun dtcCountByteIsNotPartOfCode() {
        val v = scripted("03" to listOf("SEARCHING...", "7E8 06 43 02 02 99 24 63"),
            "07" to listOf("7E8 02 47 00"))
        assertEquals(listOf("P0299", "P2463"), v.obdDtcs().map { it.code })
    }

    @Test fun linesWithoutSpacesAndOtherEcus() {
        val v = scripted("010C" to listOf("7E904410C0000", "7E804410C1AF8"))
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.001)
    }

    @Test fun staleAnswerIsIgnored() {
        val v = scripted("010C" to listOf("7E8 03 41 0D 32 AA AA AA AA"))
        assertThrows(NoResponse::class.java) { v.live(ObdPid.RPM) }
    }

    @Test fun pendingThenAnswer() {
        val v = scripted("14FFFFFF" to listOf("7E8 03 7F 14 78", "7E8 01 54"))
        v.clearModule(ecu(0x7E0))
    }

    @Test fun adapterErrorIsReported() {
        val v = scripted("0100" to listOf("CAN ERROR"))
        assertThrows(BusError::class.java) { v.supportedPids() }
    }

    @Test fun saeCodes() {
        assertEquals("U0155", saeCode(0xC1, 0x55))
        assertEquals("P0A0F", saeCode(0x0A, 0x0F))
    }

    @Test fun formulas() {
        assertEquals(-40.0, ObdPid.COOLANT.decode(intArrayOf(0))!!, 0.0)
        assertEquals(14.1, ObdPid.VOLTAGE.decode(intArrayOf(0x37, 0x14))!!, 0.001)
        assertEquals(1600.0, ObdPid.RAIL.decode(intArrayOf(0x3E, 0x80))!!, 0.001)
        assertNull(ObdPid.DPF_DP.decode(intArrayOf(0, 1, 2)))
        assertNull(ObdPid.RPM.decode(intArrayOf(1)))
        assertEquals(ObdPid.values().size, ObdPid.values().map { it.label }.toSet().size)
        assertEquals(150.0, ObdPid.BOOST_CMD.decode(intArrayOf(3, 0x12, 0xC0, 0x12, 0x00))!!, 0.001)
        assertEquals(144.0, ObdPid.BOOST_ACT.decode(intArrayOf(3, 0x12, 0xC0, 0x12, 0x00))!!, 0.001)
        assertNull(ObdPid.BOOST_ACT.decode(intArrayOf(1, 0x12, 0xC0, 0x12, 0x00)))
        assertEquals(-0.01, ObdPid.DPF_DP.decode(intArrayOf(1, 0xFF, 0xFF))!!, 0.0001)
    }

    @Test fun simulatorEndToEnd() {
        val v = car()
        val sup = v.supportedPids()
        assertTrue(sup.containsAll(listOf(0x0C, 0x23, 0x5C)))
        ObdPid.values().filter { it.pid in sup }.forEach { assertNotNull(it.name, v.live(it)) }
        assertEquals(17, v.vin().length)
        assertEquals("P0299", v.freezeFrame()!!.first)

        val r = v.readiness()
        assertTrue(r.mil)
        assertEquals(false, r.monitors.toMap()["Filtr cząstek (DPF)"])

        val all = listOf("ECM", "TCM", "CEM", "DIM", "CCM", "DDM", "PDM", "ICM")
        assertEquals(all, v.scan())
        assertEquals((all + "7B5").toSet(), v.scan(full = true).toSet())

        val cem = ecu(0x726)
        assertEquals("31343210 AB", v.identify(cem).toMap()["Numer części"])
        assertEquals("U0155-00", v.moduleDtcs(cem).single().code)
        v.clearModule(cem)
        assertTrue(v.moduleDtcs(cem).isEmpty())
    }

    @Test fun obdLinkPicksBusPerModule() {
        val v = car()
        assertEquals("B1A10-11", v.moduleDtcs(ecu(0x733)).single().code)
        assertEquals(Bus.MS, v.session.bus)
        assertNotNull(v.live(ObdPid.RPM)) // samo wraca na HS
        assertEquals(Bus.HS, v.session.bus)
        v.raw(0x740, intArrayOf(0x22, 0xF1, 0x90))
        assertEquals(Bus.MS, v.session.bus)
        assertEquals(17, v.vin().length)
    }

    @Test fun switchedElmNeedsManualChange() {
        val v = car(SimulatorLink.Kind.SWITCHED)
        assertEquals(listOf("ECM", "TCM", "CEM", "DIM"), v.scan())
        assertThrows(NoResponse::class.java) { v.moduleDtcs(ecu(0x733)) }
        v.session.selectBus(Bus.MS)
        assertEquals(listOf("CCM", "DDM", "PDM", "ICM"), v.scan())
        assertThrows(NoResponse::class.java) { v.vin() }
    }

    @Test fun plainElmCannotReachMs() {
        val v = car(SimulatorLink.Kind.PLAIN)
        assertEquals(listOf("ECM", "TCM", "CEM", "DIM"), v.scan())
        assertThrows(BusError::class.java) { v.session.selectBus(Bus.MS) }
    }

    private fun parked(kind: SimulatorLink.Kind = SimulatorLink.Kind.OBDLINK): Pair<Vehicle, SimulatorLink> {
        val sim = SimulatorLink(kind, 0).apply { drive = SimulatorLink.Drive.IGNITION }
        return Vehicle(DiagSession(sim).apply { open() }) to sim
    }

    @Test fun codingShortAndLong() {
        val (v, _) = parked()
        val cem = ecu(0x726)
        v.writeDid(cem, 0xDA01, intArrayOf(1, 2, 3, 4))
        assertArrayEquals(intArrayOf(1, 2, 3, 4), v.readDid(cem, 0xDA01))
        val long = IntArray(12) { 0xF0 - it }
        v.writeDid(cem, 0xDA02, long)
        assertArrayEquals(long, v.readDid(cem, 0xDA02))
        assertEquals(17, v.vin().length) // zwykłe ramkowanie wróciło
    }

    @Test fun longRequestFrames() {
        val sent = mutableListOf<String>()
        val link = object : ElmLink {
            override val name = "test"
            override fun monitor(durationMs: Long) = emptyList<String>()
            override fun close() {}
            override fun command(cmd: String, timeoutMs: Long): List<String> {
                sent += cmd
                return listOf(when {
                    cmd.startsWith("10") -> "72E 30 01 00" // blok po jednej ramce
                    cmd.startsWith("21") -> "72E 30 00 00"
                    cmd.startsWith("22") -> "72E 03 6E DA 02"
                    cmd.startsWith("ST") -> "?"
                    else -> "OK"
                })
            }
        }
        val s = DiagSession(link).apply { open() }
        s.request(0x726, intArrayOf(0x2E, 0xDA, 0x02) + IntArray(12) { it })
        assertEquals(listOf("100F2EDA02000102", "2103040506070809", "220A0B0000000000"),
            sent.filter { it.length == 16 })
        assertEquals("ATCAF1", sent.last { it.startsWith("ATCAF") })
    }

    @Test fun codingRefusals() {
        val (v, _) = parked()
        val cem = ecu(0x726)
        assertThrows(Refused::class.java) { v.writeDid(cem, 0xDA01, intArrayOf(1)) }
        assertThrows(Refused::class.java) { v.writeDid(cem, 0xF190, IntArray(17)) }
        assertThrows(NegativeResponse::class.java) { v.writeDid(cem, 0xDA03, intArrayOf(1)) }
        assertTrue(Vehicle.MODULES.filter { it.name in setOf("SRS", "BCM", "EPB", "PSCM", "SAS", "FSM") }.all { it.tx in Vehicle.PROTECTED })
        for (tx in Vehicle.PROTECTED) {
            assertNotNull(Vehicle.refusal(tx, intArrayOf(0x2E, 0xDA, 1, 0)))
            assertNotNull(Vehicle.refusal(tx, intArrayOf(0x31, 1, 2, 3)))
            assertNotNull(Vehicle.refusal(tx, intArrayOf(0x2F, 1, 2, 3)))
            assertNull(Vehicle.refusal(tx, intArrayOf(0x22, 0xF1, 0x90)))
            assertNull(Vehicle.refusal(tx, intArrayOf(0x14, 0xFF, 0xFF, 0xFF)))
        }
        assertNotNull(Vehicle.refusal(0x7E0, intArrayOf(0x27, 1)))
        assertNotNull(Vehicle.refusal(0x7E0, intArrayOf(0x31, 1, 0xFF, 0)))
        assertNotNull(Vehicle.refusal(0x7DF, intArrayOf(0x2E, 0, 0, 0)))
        assertNotNull(Vehicle.refusal(0x123, intArrayOf(0x22, 0, 0)))
    }

    @Test fun engineStateIsEnforced() {
        val (v, sim) = parked()
        assertTrue(v.requireState(Engine.OFF))
        assertThrows(Refused::class.java) { v.requireState(Engine.RUNNING) }
        sim.drive = SimulatorLink.Drive.IDLE
        assertTrue(v.requireState(Engine.RUNNING))
        assertThrows(Refused::class.java) { v.requireState(Engine.OFF) }
        sim.drive = SimulatorLink.Drive.DRIVING
        assertThrows(Refused::class.java) { v.requireState(Engine.RUNNING) }
        // Bez ECM stan jest nieznany, a nie "w porządku".
        assertFalse(scripted().requireState(Engine.OFF))
    }

    @Test fun routineLifecycle() {
        val (v, _) = parked()
        val p = Procedure.TEMPLATES.first { it.id == "egr" }.copy(routine = 0x0203, data = listOf(1))
        assertArrayEquals(intArrayOf(0x31, 1, 2, 3, 1), p.request(1))
        assertArrayEquals(intArrayOf(0x31, 2, 2, 3), p.request(2))
        v.startRoutine(ecu(0x7E0), p)
        assertArrayEquals(intArrayOf(0), v.routineResult(ecu(0x7E0), p))
        v.stopRoutine(ecu(0x7E0), p)
        assertThrows(NegativeResponse::class.java) { v.startRoutine(ecu(0x7E0), p.copy(routine = 0x0999)) }
    }

    @Test fun storedFormatsRoundTrip() {
        val p = Procedure("x", "Moja\tnazwa", true, 0x733, Bus.MS, Engine.OFF, 0x0203, listOf(1, 255))
        assertEquals(p.copy(name = "Moja nazwa"), Procedure.decode(p.encode()))
        Procedure.TEMPLATES.forEach { assertEquals(it, Procedure.decode(it.encode())) }
        assertNull(Procedure.decode("śmieci"))
        assertEquals(Procedure.TEMPLATES.size + 1, Procedure.merge(listOf(p, Procedure.TEMPLATES[0].copy(routine = 1))).size)
        val b = Backup(5, "", "CEM", 0x726, Bus.HS, 0xDA01, listOf(1, 2))
        assertEquals(b, Backup.decode(b.encode()))
        assertNull(parseHex("0G")); assertNull(parseHex("123"))
    }

    @Test fun snapshotDiff() {
        val a = Snapshot.encode(mapOf(0xDA01 to intArrayOf(1, 2), 0xDA02 to intArrayOf(9)))
        val b = Snapshot.encode(mapOf(0xDA01 to intArrayOf(1, 3), 0xDA02 to intArrayOf(9)))
        assertEquals("DA01\nbajt 1: 02 → 03", Snapshot.diff(a, b))
        assertTrue(Snapshot.diff(a, a).startsWith("Brak różnic"))
    }

    @Test fun csvAndAnalysis() {
        val cols = listOf(ObdPid.COOLANT, ObdPid.EGT).map { LogColumn(it.name, it.label, it.unit) }
        val csv = Csv.header(cols) + (0..60).joinToString("") { i ->
            Csv.row(java.util.Date(0), i * 1000L, listOf(60.0 + i, if (i in 10..40) 600.0 else if (i == 50) null else 200.0))
        }
        assertTrue(csv.lines()[1].contains(";0,00;60,00;200,00"))
        assertTrue(csv.lines()[51].endsWith(";110,00;"))
        val (t, c) = Csv.parse(csv)
        assertEquals(61, t.size)
        assertEquals(listOf(Triple(10.0, 30.0, 600.0)), TripAnalysis.hotWindows(t, c.values.last()))
        val r = TripAnalysis.report(csv)
        assertTrue(r, r.contains("Do 70 °C: 10,0 s") && r.contains("Prawdopodobne od 10,0 s"))
        val keys = ObdPid.values().map { it.name } + BOOST
        assertTrue(PRESETS.values.flatten().all { it in keys })
    }

    @Test fun formulaParser() {
        fun f(t: String, vararg b: Int) = Formula.parse(t)?.eval(b)
        assertEquals(20.26, f("X/10-273,14", 0x0B, 0x76)!!, 0.01)
        assertEquals(-3.0, f("(A-B)*-1", 5, 2)!!, 0.0)
        assertEquals(-1.0, f("S", 0xFF, 0xFF)!!, 0.0)
        assertEquals(-2.5, f("X/16-512", 0x1F, 0xD8)!!, 0.0)
        // Surowa wartość z prawdziwego S80 D5 2008, kierownica prawie prosto.
        assertEquals(2.2, P3.OTHER.first { it.id == 0x3302 }.value(intArrayOf(0, 22))!!, 0.001)
        assertEquals(-90.0, P3.OTHER.first { it.id == 0x3302 }.value(intArrayOf(0xFC, 0x7C))!!, 0.001)
        assertEquals(-45.0, f("T*45/1024", 0xFC, 0x00, 7, 7)!!, 0.001)
        assertNull(f("B", 1)); assertNull(f("A/0", 1)); assertNull(f("X"))
        for (bad in listOf("", "A+", "(A", "A B C)", "2..3", "Z")) assertNull(bad, Formula.parse(bad))
    }

    @Test fun d2FramesFromRealCar() {
        // Ramki zapisane na V50 (VolvoDiagToolkit).
        val r = Recorder("?", "?", emptyList())
        val link = object : ElmLink by r {
            override fun command(cmd: String, timeoutMs: Long): List<String> {
                r.command(cmd)
                return listOf(when {
                    cmd == "CD11A60005010000" -> "00 40 00 21 CE 11 E6 00 05 0B 76 00"
                    cmd.startsWith("CD") -> "NO DATA"
                    cmd == "010C" -> "7E8 04 41 0C 1A F8"
                    cmd.startsWith("ST") -> "?"
                    else -> "OK"
                })
            }
        }
        val v = Vehicle(DiagSession(link).apply { open() })
        assertArrayEquals(intArrayOf(0x0B, 0x76), v.session.readD2(0x11, 0x05))
        assertThrows(NoResponse::class.java) { v.session.readD2(0x11, 0x06) }
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.0) // powrót do zwykłego OBD
        val sent = r.sent.dropWhile { it != "ATSP7" }
        assertTrue(sent.indexOf("ATCAF1") in 0 until sent.indexOf("010C"))
        assertTrue(sent.indexOf("ATSP6") in 0 until sent.indexOf("010C"))
    }

    @Test fun edc16TableNeedsProof() {
        val v = car()
        val c = v.checkEdc16()!!
        assertEquals(c.compared.joinToString { "${it.ref.pid} ${it.obd} ${it.volvo}" }, Edc16.Verdict.MATCH, c.verdict)
        val boost = Edc16.params(c.address, true).first { it.id == 0x7E }
        assertNotNull(v.extra(boost))
        assertTrue(ExtraParam.BATTERY.all { v.extra(it) != null })
        assertNull(scripted().checkEdc16())

        fun cmp(i: Int, obd: Double?, volvo: Double) = Edc16.Compared(Edc16.REFS[i], obd, volvo)
        // Jedna niezgodna wartość wystarcza, żeby odrzucić całą tablicę.
        assertEquals(Edc16.Verdict.MISMATCH, Edc16.verdict(listOf(cmp(0, 90.0, 90.0), cmp(3, 100.0, 100.0), cmp(5, 14.0, 14.0), cmp(2, 100.0, 200.0))))
        assertEquals(Edc16.Verdict.UNSURE, Edc16.verdict(listOf(cmp(0, null, 90.0), cmp(3, null, 100.0), cmp(5, null, 14.0), cmp(2, null, 100.0))))
        assertEquals(Edc16.Verdict.MISMATCH, Edc16.verdict(listOf(cmp(0, null, 90.0), cmp(3, null, 20.0), cmp(5, null, 14.0), cmp(2, null, 100.0))))
        assertEquals(Edc16.Verdict.MISMATCH, Edc16.verdict(listOf(cmp(1, 0.0, 0.0), cmp(4, 0.0, 0.0))))
    }

    @Test fun extraParamStorage() {
        for (p in ExtraParam.BATTERY + Edc16.params(0x11, false)) {
            assertEquals(p, ExtraParam.decode(p.encode()))
            assertNotNull(Formula.parse(p.formula))
        }
        val keys = Edc16.params(0x11, true).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun p3TableNeedsProof() {
        val v = car()
        val c = v.checkP3()!!
        assertEquals(c.compared.joinToString { "${it.ref.pid} ${it.obd} ${it.volvo}" }, Edc16.Verdict.MATCH, c.verdict)
        assertNull(scripted().checkP3())
        val all = P3.ECM + P3.OTHER
        all.forEach { assertNotNull(it.name, Formula.parse(it.formula)); assertEquals(it, ExtraParam.decode(it.encode())) }
        assertEquals(all.size, all.map { it.name }.toSet().size)
        assertEquals(12.4, v.extra(P3.ECM[0])!!, 0.001)
        assertNotNull(v.extra(P3.OTHER.first { it.bus == Bus.MS }))
    }

    @Test fun healthAndConfig() {
        val v = car()
        val h = v.health().associate { it.first.label to it.second }
        assertEquals("312", h["Udane wypalania"])
        assertEquals("41 42 43 44 45 46 47 48", h["Cylinder 1"])
        assertEquals("250000 km", h["Przebieg"])
        assertNull(h["Poziom oleju"]) // brak odpowiedzi nie może wyglądać jak wartość
        val raw = v.readDid(ecu(0x726), P3.CONFIG_DID)
        assertEquals(254, raw.size)
        val c = P3.decodeConfig(raw)!!.toMap()
        assertEquals("D5244T4 (D5 185 KM)", c["Silnik"])
        assertEquals("TF-80SC AWD (automat)", c["Skrzynia"])
        assertNull(P3.decodeConfig(raw.copyOf().also { it[6] = 1 })) // zła suma kontrolna
    }

    @Test fun faultDescriptions() {
        fun d(c: String) = Dtc("", c, DtcState.ACTIVE).description
        assertTrue(d("P2263-00").startsWith("Układ doładowania"))
        assertTrue(d("P0675-13").endsWith("przerwa w obwodzie"))
        assertTrue(d("P1234").contains("Volvo"))
    }

    /** Auto, w którym silnik słucha tylko pod nagłówkiem [header]. */
    private fun carWithEcmOn(header: String, reply: String): Pair<Vehicle, MutableList<String>> {
        val sent = mutableListOf<String>()
        var sh = ""
        val link = object : ElmLink {
            override val name = "test"
            override fun monitor(durationMs: Long) = listOf("0A0 01 02", "1A5 03")
            override fun close() {}
            override fun command(cmd: String, timeoutMs: Long): List<String> {
                sent += cmd
                if (cmd.startsWith("ATSH")) sh = cmd.drop(4)
                return when {
                    cmd == "ATRV" -> listOf("12.1V")
                    cmd.startsWith("AT") -> listOf("OK")
                    cmd.startsWith("ST") -> listOf("?")
                    sh == header && cmd == "0100" -> listOf("18 DA F1 18 06 41 00 00 00 00 00".takeIf { header.length == 6 } ?: "", "$reply 06 41 00 98 3B A0 12")
                    sh == header && cmd == "010C" -> listOf("$reply 04 41 0C 1A F8")
                    sh == "756" && cmd == "3E00" -> listOf("75E 02 7E 00")
                    else -> listOf("NO DATA")
                }
            }
        }
        return Vehicle(DiagSession(link).apply { open() }) to sent
    }

    @Test fun engineFoundByFunctionalAddress() {
        val (v, _) = carWithEcmOn("7DF", "7E8")
        assertTrue(0x0C in v.findEcm())
        assertEquals(EcmPath.FUNCTIONAL, v.session.ecmPath)
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.0)
        assertTrue(v.ping(ecu(0x756)))
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.0)
        assertTrue(v.ping(ecu(0x7E0)))
    }

    @Test fun engineFoundBy29BitAddress() {
        val (v, sent) = carWithEcmOn("DB33F1", "18 DA F1 10")
        assertTrue(0x0C in v.findEcm()) // odpowiedź skrzyni (18) jest pominięta
        assertEquals(EcmPath.EXT29, v.session.ecmPath)
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.0)
        assertTrue(v.ping(ecu(0x756))) // powrót do 11 bitów
        assertEquals("ATSP6", sent.last { it.startsWith("ATSP") })
        assertEquals(1726.0, v.live(ObdPid.RPM)!!, 0.0)
    }

    @Test fun silentEngineIsExplained() {
        val (v, _) = carWithEcmOn("XXX", "")
        assertThrows(NoResponse::class.java) { v.findEcm() }
        assertEquals(EcmPath.PHYSICAL, v.session.ecmPath)
        val t = v.connectionTest()
        assertTrue(t, t.contains("EPB 756: odpowiada") && t.contains("ECM 7E0: brak odpowiedzi") && t.contains("pozycji II") && t.contains("2 ramek"))
        assertTrue(car().connectionTest().contains("Silnik odpowiada"))
    }

    @Test fun elementTestsOnlyReadAndJudge() {
        val known = Vehicle.MODULES.map { it.tx }.toSet()
        assertTrue(Check.ALL.all { it.tx in known && it.signals.isNotEmpty() })
        assertEquals(Check.ALL.size, Check.ALL.map { it.name }.toSet().size)
        fun c(name: String) = Check.ALL.first { it.name.startsWith(name) }
        fun v(name: String, vararg d: List<Double>) = c(name).evaluate(d.toList()).first
        assertEquals(Verdict.OK, v("Ciśnienie paliwa", listOf(388.8), listOf(400.0, 408.7))) // odczyty z prawdziwego S80
        assertEquals(Verdict.WARN, v("Ciśnienie paliwa", listOf(400.0), listOf(250.0)))
        assertEquals(Verdict.UNKNOWN, v("Ciśnienie paliwa", listOf(400.0), listOf()))
        assertEquals(Verdict.OK, v("Wybierak", listOf(0.0, 1.0, 2.0, 3.0)))
        assertEquals(Verdict.WARN, v("Wybierak", listOf(0.0, 1.0)))
        assertEquals(Verdict.WARN, v("Czujniki prędkości", listOf(25.0), listOf(25.0), listOf(0.0), listOf(25.0)))
        assertEquals(Verdict.WARN, v("Czujnik doładowania", listOf(100.0), listOf(100.0), listOf(800.0)))
        assertEquals(Verdict.OK, v("Silniczki", listOf(0.1, 9.0), listOf(0.1, 8.0)))
        // Test przez protokół, na symulowanym aucie.
        val car = car()
        val charge = c("Ładowanie")
        assertEquals(Verdict.OK, charge.evaluate(charge.signals.map { listOf(it.read(car)!!) }).first)
    }

    @Test fun valuesSeenInRealS80() {
        fun p(id: Int) = P3.OTHER.first { it.id == id }
        assertNull(p(0x2B35).value(intArrayOf(0x7F, 0xFF))) // pokazywało 1310,7 mm
        assertNull(p(0x1E16).value(intArrayOf(0xFF, 0xFF))) // pokazywało przełożenie 16,0
        assertEquals(4.148, p(0x1E19).value(intArrayOf(0x10, 0x34))!!, 0.001)
        assertEquals(-0.001, p(0x2B11).value(intArrayOf(0xFF, 0xFF))!!, 1e-9) // -1 to prawdziwy pomiar
        assertEquals(255.0, p(0x2B06).value(intArrayOf(0xFF))!!, 0.0)
        assertEquals("N", P3.texts(p(0x6310))[2])
    }

    @Test fun savedParametersGetCorrectedFormulas() {
        val angle = P3.OTHER.first { it.id == 0x3302 }
        assertEquals(angle, P3.refresh(angle.copy(formula = "X/10-780")))
        val disc = P3.OTHER.first { it.id == 0x2B37 }
        assertEquals(disc, P3.refresh(disc.copy(name = "Tarcza tylna lewa: temperatura", unit = "°C")))
        val soot = P3.ECM.first().copy(sure = true)
        assertTrue(P3.refresh(soot).sure)
        val own = angle.copy(name = "Mój parametr", formula = "X")
        assertEquals(own, P3.refresh(own))
        assertEquals(65535.0, own.value(intArrayOf(0xFF, 0xFF))!!, 0.0)
    }

    @Test fun onlyReadsSkipConfirmation() {
        assertTrue(Vehicle.isReadOnly(intArrayOf(0x22, 0xF1, 0x90)))
        for (sid in listOf(0x04, 0x10, 0x11, 0x14, 0x27, 0x2E, 0x2F, 0x31))
            assertFalse(Vehicle.isReadOnly(intArrayOf(sid)))
    }
}

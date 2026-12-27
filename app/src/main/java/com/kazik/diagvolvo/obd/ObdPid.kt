package com.kazik.diagvolvo.obd

private fun w(b: IntArray, i: Int = 0) = b[i] * 256 + b[i + 1]
private fun pct(b: IntArray) = b[0] * 100.0 / 255

/**
 * Dane bieżące SAE J1979 (tryb 01). Podstawowe wzory pochodzą z OpenVolvoDiag (MIT).
 * Po połączeniu widoczne są tylko PID-y, których obsługę zgłosi sterownik silnika.
 * [formula] zwraca null, gdy sterownik oznaczył daną wartość jako niedostępną.
 */
enum class ObdPid(
    val pid: Int, val label: String, val unit: String,
    val min: Double, val max: Double, val size: Int,
    val formula: (IntArray) -> Double?
) {
    RPM(0x0C, "Obroty silnika", "obr/min", 0.0, 5500.0, 2, { w(it) / 4.0 }),
    SPEED(0x0D, "Prędkość", "km/h", 0.0, 250.0, 1, { it[0].toDouble() }),
    COOLANT(0x05, "Temp. płynu chłodzącego", "°C", -40.0, 130.0, 1, { it[0] - 40.0 }),
    OIL_TEMP(0x5C, "Temp. oleju", "°C", -40.0, 160.0, 1, { it[0] - 40.0 }),
    LOAD(0x04, "Obciążenie silnika", "%", 0.0, 100.0, 1, ::pct),
    MAP(0x0B, "Ciśnienie w kolektorze (MAP)", "kPa", 0.0, 255.0, 1, { it[0].toDouble() }),
    BARO(0x33, "Ciśnienie atmosferyczne", "kPa", 0.0, 120.0, 1, { it[0].toDouble() }),
    MAF(0x10, "Przepływ powietrza (MAF)", "g/s", 0.0, 300.0, 2, { w(it) / 100.0 }),
    IAT(0x0F, "Temp. powietrza dolotowego", "°C", -40.0, 100.0, 1, { it[0] - 40.0 }),
    RAIL(0x23, "Ciśnienie na listwie CR", "bar", 0.0, 2000.0, 2, { w(it) / 10.0 }),
    RAIL_ABS(0x59, "Ciśnienie na listwie (abs.)", "bar", 0.0, 2000.0, 2, { w(it) / 10.0 }),
    FUEL_PRESSURE(0x0A, "Ciśnienie paliwa", "kPa", 0.0, 765.0, 1, { it[0] * 3.0 }),
    INJ_TIMING(0x5D, "Kąt wtrysku", "°", -50.0, 50.0, 2, { w(it) / 128.0 - 210 }),
    FUEL_RATE(0x5E, "Zużycie paliwa", "l/h", 0.0, 50.0, 2, { w(it) / 20.0 }),
    EGR(0x2C, "EGR zadany", "%", 0.0, 100.0, 1, ::pct),
    EGR_ERROR(0x2D, "Uchyb EGR", "%", -100.0, 100.0, 1, { it[0] * 100.0 / 128 - 100 }),
    EGT(0x78, "Temp. spalin (czujnik 1)", "°C", 0.0, 900.0, 3,
        { if (it[0] and 1 == 0) null else w(it, 1) / 10.0 - 40 }),
    DPF_DP(0x7A, "Różnica ciśnień DPF", "kPa", 0.0, 50.0, 3,
        { if (it[0] and 1 == 0) null else w(it, 1) / 100.0 }),
    DPF_TEMP(0x7C, "Temp. przed DPF", "°C", 0.0, 900.0, 3,
        { if (it[0] and 1 == 0) null else w(it, 1) / 10.0 - 40 }),
    CAT_TEMP(0x3C, "Temp. katalizatora", "°C", 0.0, 1000.0, 2, { w(it) / 10.0 - 40 }),
    PEDAL_D(0x49, "Pedał gazu D", "%", 0.0, 100.0, 1, ::pct),
    PEDAL_E(0x4A, "Pedał gazu E", "%", 0.0, 100.0, 1, ::pct),
    PEDAL_REL(0x5A, "Pedał gazu (wzgl.)", "%", 0.0, 100.0, 1, ::pct),
    THROTTLE(0x11, "Przepustnica", "%", 0.0, 100.0, 1, ::pct),
    THROTTLE_REL(0x45, "Przepustnica (wzgl.)", "%", 0.0, 100.0, 1, ::pct),
    THROTTLE_CMD(0x4C, "Przepustnica zadana", "%", 0.0, 100.0, 1, ::pct),
    TORQUE_REQ(0x61, "Moment żądany", "%", -125.0, 130.0, 1, { it[0] - 125.0 }),
    TORQUE_ACT(0x62, "Moment rzeczywisty", "%", -125.0, 130.0, 1, { it[0] - 125.0 }),
    TORQUE_REF(0x63, "Moment odniesienia", "Nm", 0.0, 600.0, 2, { w(it).toDouble() }),
    ABS_LOAD(0x43, "Obciążenie bezwzględne", "%", 0.0, 300.0, 2, { w(it) * 100.0 / 255 }),
    LAMBDA(0x44, "Lambda zadana", "λ", 0.0, 2.0, 2, { w(it) / 32768.0 }),
    TIMING(0x0E, "Wyprzedzenie zapłonu", "°", -64.0, 64.0, 1, { it[0] / 2.0 - 64 }),
    STFT(0x06, "Korekta paliwa krótka", "%", -25.0, 25.0, 1, { it[0] * 100.0 / 128 - 100 }),
    LTFT(0x07, "Korekta paliwa długa", "%", -25.0, 25.0, 1, { it[0] * 100.0 / 128 - 100 }),
    VOLTAGE(0x42, "Napięcie sterownika", "V", 10.0, 16.0, 2, { w(it) / 1000.0 }),
    FUEL_LEVEL(0x2F, "Poziom paliwa", "%", 0.0, 100.0, 1, ::pct),
    AMBIENT(0x46, "Temp. zewnętrzna", "°C", -40.0, 60.0, 1, { it[0] - 40.0 }),
    RUNTIME(0x1F, "Czas od rozruchu", "s", 0.0, 7200.0, 2, { w(it).toDouble() }),
    MIL_DIST(0x21, "Dystans z kontrolką MIL", "km", 0.0, 65535.0, 2, { w(it).toDouble() }),
    MIL_TIME(0x4D, "Czas z kontrolką MIL", "min", 0.0, 65535.0, 2, { w(it).toDouble() }),
    CLEAR_WARMUPS(0x30, "Rozgrzania od kasowania", "", 0.0, 255.0, 1, { it[0].toDouble() }),
    CLEAR_DIST(0x31, "Dystans od kasowania", "km", 0.0, 65535.0, 2, { w(it).toDouble() }),
    CLEAR_TIME(0x4E, "Czas od kasowania", "min", 0.0, 65535.0, 2, { w(it).toDouble() });

    /** [data] to bajty po echu PID-u. */
    fun decode(data: IntArray): Double? = if (data.size < size) null else formula(data)
}

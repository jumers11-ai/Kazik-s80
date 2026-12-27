package com.kazik.diagvolvo.obd

private fun w(b: IntArray, i: Int = 0) = b[i] * 256 + b[i + 1]
private fun sw(b: IntArray, i: Int = 0) = w(b, i).let { if (it >= 0x8000) it - 0x10000 else it }
/** Pole wielowartościowego PID-u; bajt A mówi, które pola sterownik naprawdę wypełnia. */
private fun has(b: IntArray, bit: Int) = b[0] shr bit and 1 == 1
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
        { if (it[0] and 1 == 0) null else sw(it, 1) / 100.0 }),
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
    CLEAR_TIME(0x4E, "Czas od kasowania", "min", 0.0, 65535.0, 2, { w(it).toDouble() }),
    O2_LAMBDA(0x24, "Lambda zmierzona", "λ", 0.0, 2.0, 4, { w(it) / 32768.0 }),
    BOOST_CMD(0x70, "Doładowanie zadane", "kPa", 0.0, 350.0, 5, { if (has(it, 0)) w(it, 1) / 32.0 else null }),
    BOOST_ACT(0x70, "Doładowanie zmierzone", "kPa", 0.0, 350.0, 5, { if (has(it, 1)) w(it, 3) / 32.0 else null }),
    VGT_CMD(0x71, "Geometria turbiny zadana", "%", 0.0, 100.0, 3, { if (has(it, 0)) it[1] * 100.0 / 255 else null }),
    VGT_ACT(0x71, "Geometria turbiny", "%", 0.0, 100.0, 3, { if (has(it, 1)) it[2] * 100.0 / 255 else null }),
    RAIL_CMD(0x6D, "Ciśnienie na listwie zadane", "bar", 0.0, 2000.0, 5, { if (has(it, 0)) w(it, 1) / 10.0 else null }),
    FUEL_TEMP(0x6D, "Temp. paliwa", "°C", -40.0, 120.0, 6, { if (has(it, 2)) it[5] - 40.0 else null }),
    EGR_ACT(0x69, "EGR rzeczywisty", "%", 0.0, 100.0, 3, { if (has(it, 1)) it[2] * 100.0 / 255 else null }),
    EGR_TEMP(0x6B, "Temp. EGR", "°C", -40.0, 215.0, 2, { if (has(it, 0)) it[1] - 40.0 else null }),
    EXH_PRESSURE(0x73, "Ciśnienie spalin", "kPa", 0.0, 650.0, 3, { if (has(it, 0)) w(it, 1) / 100.0 else null }),
    CAC_TEMP(0x77, "Temp. za intercoolerem", "°C", -40.0, 215.0, 2, { if (has(it, 0)) it[1] - 40.0 else null }),
    REGEN(0x8B, "Wypalanie DPF (1 = trwa)", "", 0.0, 1.0, 2, { if (has(it, 0)) (it[1] and 1).toDouble() else null }),
    REGEN_DIST(0x8B, "Średni dystans między wypaleniami", "km", 0.0, 2000.0, 7, { if (has(it, 4)) w(it, 5).toDouble() else null });

    /** [data] to bajty po echu PID-u. */
    fun decode(data: IntArray): Double? = if (data.size < size) null else formula(data)
}

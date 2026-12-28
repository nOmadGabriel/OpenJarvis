package app.assistente

/** Vozes do app, na ordem em que aparecem em Ajustes. [number] é o lugar dela no modelo. */
enum class Voice(val label: String, val number: Int) {
    F5("Feminina 5", 4), M5("Masculina 5", 9),
    F1("Feminina 1", 0), M1("Masculina 1", 5),
    F2("Feminina 2", 1), M2("Masculina 2", 6),
    F3("Feminina 3", 2), M3("Masculina 3", 7),
    F4("Feminina 4", 3), M4("Masculina 4", 8),
}

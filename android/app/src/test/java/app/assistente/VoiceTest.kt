package app.assistente

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.itadaki.bzip2.BZip2OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test
    fun `numeros por extenso`() {
        mapOf(
            0L to "zero", 14L to "quatorze", 21L to "vinte e um", 100L to "cem", 101L to "cento e um", 1000L to "mil",
            1500L to "mil e quinhentos", 1822L to "mil oitocentos e vinte e dois", 2026L to "dois mil e vinte e seis",
            1_000_000L to "um milhão", 2_500_000L to "dois milhões e quinhentos mil", 300_000L to "trezentos mil",
        ).forEach { (value, text) -> assertEquals(text, Numbers.words(value)) }
        assertEquals("duzentas e duas", Numbers.words(202, feminine = true))
    }

    @Test
    fun `textos do app viram palavras`() {
        mapOf(
            "São 15:04." to "São quinze e quatro.",
            "Dentista, segunda, dia 28, às 15h. Posso marcar?" to "Dentista, segunda, dia vinte e oito, às quinze horas. Posso marcar?",
            "às 9h30" to "às nove e trinta",
            "das 14h às 1h" to "das quatorze horas às uma hora",
            "em 1/5/2026" to "em primeiro de maio de dois mil e vinte e seis",
            "Hoje é domingo, 1º de janeiro." to "Hoje é domingo, primeiro de janeiro.",
            "2 reuniões, 2 dias e 1 pessoa" to "duas reuniões, dois dias e uma pessoa",
            "nasceu em 1822 mas viveu 2 milhões de anos; 21 milhões" to "nasceu em mil oitocentos e vinte e dois mas viveu dois milhões de anos; vinte e um milhões",
            "R$ 10,50 e US$ 3 milhões" to "dez reais e cinquenta centavos e três milhões de dólares",
            "3,14 e 0,05%" to "três vírgula quatorze e zero vírgula zero cinco por cento",
            "300.000 km/s, 80 km/h, 25°C" to "trezentos mil quilômetros por segundo, oitenta quilômetros por hora, vinte e cinco graus Celsius",
            "século XIX e séculos XVI e XVII" to "século dezenove e séculos dezesseis e dezessete",
            "1914-1918, a 2ª guerra" to "mil novecentos e quatorze a mil novecentos e dezoito, a segunda guerra",
            "H2O" to "H dois O",
        ).forEach { (from, to) -> assertEquals(to, Numbers.spell(from)) }
        listOf("99:99", "45/13", "12345678901234567890", "1.2.3", "007", "R$ 1.234.567.890.123.456.789.000").forEach {
            assertFalse(it, Numbers.spell(it).any(Char::isDigit))
        }
    }

    @Test
    fun `limpa o texto e divide em frases`() {
        assertEquals("<pt>Ola\u0301 voce\u0302, tudo bem?</pt>", Supertonic.clean("Olá  você , tudo bem?"))
        assertEquals("<pt>Rock e Roll.</pt>", Supertonic.clean("Rock & Roll"))
        assertEquals("", Supertonic.clean("..."))
        assertEquals(listOf("Pronto, marquei.", "Até mais!"), Supertonic.phrases("Pronto, marquei. Até mais!\n…"))
        val text = "O céu é azul porque a luz do Sol se espalha no ar, e o azul se espalha bem mais que o vermelho, como mostrou " +
            "Rayleigh no século XIX, em um trabalho que ficou famoso no mundo todo, e que ainda hoje é ensinado nas escolas. Quer saber mais?"
        val parts = Supertonic.phrases(text)
        assertEquals(text, parts.joinToString(" "))
        assertTrue(parts.first().length <= 60 && parts.all { it.length <= 160 })
        assertEquals(listOf("sem nenhuma pausa"), Supertonic.phrases("sem nenhuma pausa"))
    }

    private fun pack(names: Collection<String>): ByteArray {
        val tar = ByteArrayOutputStream()
        names.forEachIndexed { i, name ->
            val data = ByteArray(700 * i + 3) { it.toByte() }
            val header = ByteArray(512)
            "pasta/$name".toByteArray().copyInto(header)
            "%011o".format(data.size).toByteArray().copyInto(header, 124)
            tar.write(header)
            tar.write(data)
            tar.write(ByteArray((512 - data.size % 512) % 512))
        }
        tar.write(ByteArray(1024))
        return ByteArrayOutputStream().also { out -> BZip2OutputStream(out).use { it.write(tar.toByteArray()) } }.toByteArray()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `abre o pacote de vozes e recusa o que nao confere`() {
        val folder = Files.createTempDirectory("vozes").toFile()
        val good = pack(VoicePack.WORLD.files + "../intruso.txt")
        var read = 0L
        VoicePack.WORLD.unpack(good.inputStream(), folder, sha(good)) { read = it }
        assertEquals(good.size.toLong(), read)
        assertEquals(VoicePack.WORLD.files, folder.list()!!.toSet())
        assertEquals(703L, File(folder, VoicePack.WORLD.files.elementAt(1)).length())
        assertThrows(IllegalStateException::class.java) { VoicePack.WORLD.unpack(good.inputStream(), folder, sha(byteArrayOf())) {} }
        assertThrows(Exception::class.java) { VoicePack.WORLD.unpack(good.copyOf(good.size / 2).inputStream(), folder, sha(good)) {} }
        folder.deleteRecursively()
    }

    @Test
    fun `cada voz tem o seu lugar no modelo`() {
        assertEquals((0 until Supertonic.VOICES).toSet(), Voice.entries.filter { it.pack == VoicePack.WORLD }.map { it.number }.toSet())
        assertTrue(Voice.entries.filter { it.pack == VoicePack.BRAZIL }.all { "${it.file}.safetensors" in VoicePack.BRAZIL.files })
        assertEquals(3, Voice.entries.count { it.file != null })
    }

    @Test
    fun `escolhe uma voz que esteja no celular`() {
        val both: (VoicePack) -> Boolean = { true }
        val brazil: (VoicePack) -> Boolean = { it == VoicePack.BRAZIL }
        val world: (VoicePack) -> Boolean = { it == VoicePack.WORLD }
        assertEquals(Voice.VITOR, Voice.pick("VITOR", both))
        assertEquals("quem nunca escolheu continua com a de antes", Voice.F5, Voice.pick(null, both))
        assertEquals(Voice.CLARICE, Voice.pick(null, brazil))
        assertEquals("a escolhida foi apagada", Voice.CLARICE, Voice.pick("M5", brazil))
        assertEquals(Voice.F5, Voice.pick("OTAVIO", world))
        assertEquals(null, Voice.pick("OTAVIO") { false })
    }

    @Test
    fun `texto para as vozes brasileiras`() {
        assertEquals("Às quinze horas, custa dezesseis reais.", Supertonic.plain("Às 15h , custa R$ 16"))
        assertEquals("", Supertonic.plain("..."))
        assertEquals(listOf("Pronto, marquei.", "Até mais!"), Supertonic.sentences("Pronto, marquei. Até mais!"))
    }
}

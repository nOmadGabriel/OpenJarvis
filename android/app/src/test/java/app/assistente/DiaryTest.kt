package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiaryTest {
    private fun personal(said: String) = Diary.isPersonal(CommandParser.parse(said).let { if (it is Command.Unknown) Ask.guess(said) else it }, said)

    @Test
    fun `esconde titulos itens e numeros`() {
        assertEquals("anote na lista de • • e •", Diary.mask("Anote na lista de compras: leite e ovos"))
        assertEquals("marque • amanha as •", Diary.mask("Marque psiquiatra amanhã às 15h"))
        assertEquals("anote que a • do • e •", Diary.mask("anote que a senha do wifi é gato123"))
    }

    @Test
    fun `sabe o que e pessoal`() {
        listOf("anote comprar leite", "marque dentista amanhã às 10h", "o que eu tenho hoje", "alarme para as 7", "qual é a minha senha do banco", "apaga o leite", "manda uma mensagem para a Ana")
            .forEach { assertTrue(it, personal(it)) }
        listOf("que horas são", "por que o céu é azul", "toca Legião Urbana", "aumenta o volume").forEach { assertFalse(it, personal(it)) }
    }

    @Test
    fun `descreve sem o conteudo`() {
        val said = Diary.describe(CommandParser.parse("anote na lista de compras leite e ovos"))
        assertTrue(said, said.startsWith("Nota, escrever"))
        assertFalse(said, "leite" in said || "compras" in said)
    }

    @Test
    fun `erro nao leva a chave`() {
        val said = Diary.trace(IllegalStateException("falhou com AIzaSyA-123_x aqui"), quiet = false)
        assertTrue(said, "falhou com (chave) aqui" in said && "DiaryTest.kt" in said)
        assertFalse("falhou" in Diary.trace(IllegalStateException("falhou"), quiet = true))
    }
}

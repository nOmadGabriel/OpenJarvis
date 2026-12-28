package app.assistente

import app.assistente.NoteOrder.Erase
import app.assistente.NoteOrder.Open
import app.assistente.NoteOrder.Read
import app.assistente.NoteOrder.Write
import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesTest {
    private val now = LocalDateTime.of(2026, 12, 27, 10, 0)

    private fun check(phrase: String, expected: NoteOrder?) =
        assertEquals(phrase, expected, (CommandParser.parse(phrase, now) as? Command.Note)?.order)

    @Test
    fun `escrever`() {
        check("Anote comprar leite", Write(text = "Comprar leite"))
        check("Jarvis, por favor, anota aí: ligar para o João amanhã.", Write(text = "Ligar para o João amanhã"))
        check("Anote que o portão é 45-12, bloco B", Write(text = "O portão é 45-12, bloco B"))
        check("Escreva no bloco de notas: trocar o óleo do carro", Write(text = "Trocar o óleo do carro"))
        check("anote no bloco de notas que a senha do wifi é gato123", Write(text = "A senha do wifi é gato123"))
        check("Anote pagar R$ 45,90 na padaria no meu bloco de notas", Write(text = "Pagar R$ 45,90 na padaria"))
        check("Crie uma nota: ideias para o presente", Write(text = "Ideias para o presente"))
        check("nova nota comprar pilhas", Write(text = "Comprar pilhas"))
        check("Abra o bloco de notas e escreva comprar leite", Write(text = "Comprar leite"))
        check("pode anotar uma coisa", Write())
        check("registre a leitura do hidrômetro 1234", Write(text = "A leitura do hidrômetro 1234"))
    }

    @Test
    fun `ditar`() {
        listOf("anote", "Anote aí", "quero ditar uma nota", "crie uma nota", "abra o bloco de notas e escreva", "escreva o que eu ditar",
            "Abra o bloco de notas e escreva o que eu ditar", "escreva no bloco de notas", "escreva no bloco de notas o que eu ditar", "nova anotação",
        ).forEach { check(it, Write()) }
        check("crie uma lista de compras", Write("de compras"))
        check("anote na lista de compras", Write("de compras"))
        listOf("pronto", "Só isso.", "é só", "terminei", "não", "pode parar", "chega", "acabou, obrigado").forEach { assertTrue(it, NoteParser.endsDictation(it)) }
        listOf("pronto socorro às 10", "comprar pão", "fim de semana na praia", "não esquecer o guarda-chuva", "só leite desnatado").forEach { assertTrue(it, !NoteParser.endsDictation(it)) }
    }

    @Test
    fun `listas`() {
        check("Anote leite, ovos e pão na lista de compras", Write("de compras", "Leite, ovos e pão"))
        check("coloque arroz na minha lista do mercado", Write("do mercado", "Arroz"))
        check("adiciona café à lista de compras", Write("de compras", "Café"))
        check("anote na lista de compras leite e ovos", Write("de compras", "Leite e ovos"))
        assertEquals(listOf("Leite", "Ovos", "Pão"), NoteParser.items("Leite, ovos e pão"))
        assertEquals(listOf("Leite", "Ovos", "Pão"), NoteParser.items("leite, ovos, e pão."))
    }

    @Test
    fun `ler e abrir`() {
        listOf("Leia minhas notas", "leia o bloco de notas", "recite os itens registrados", "o que eu anotei", "o que tem no bloco de notas", "minhas anotações",
            "Quais são as minhas notas?", "me fale o que está escrito no bloco de notas", "leia todas as notas", "leia tudo o que eu anotei",
        ).forEach { check(it, Read()) }
        check("leia a lista de compras", Read("de compras"))
        check("O que tem na lista do mercado?", Read("do mercado"))
        check("lista de compras", Read("de compras"))
        listOf("Abra o bloco de notas e recite os itens registrados", "abra o bloco de notas e leia para mim", "abra minhas notas e leia tudo").forEach { check(it, Read(open = true)) }
        check("abra a lista de compras e leia os itens", Read("de compras", open = true))
        check("Abra o bloco de notas", Open())
        check("abra a lista de compras", Open("de compras"))
    }

    @Test
    fun `apagar`() {
        check("apague a última nota", Erase(last = true))
        check("apague a nota do leite", Erase(text = "Leite"))
        check("tire o leite da lista de compras", Erase("de compras", "Leite"))
        check("risca ovos da lista de compras", Erase("de compras", "Ovos"))
        check("apague o último item da lista de compras", Erase("de compras", last = true))
        check("limpe a lista de compras", Erase("de compras", all = true))
        check("apague todas as notas", Erase(all = true))
        check("apague tudo do bloco de notas", Erase(all = true))
        check("limpe o bloco de notas", Erase(all = true))
        check("apague a nota", Erase())
        assertEquals(true, NoteParser.confirmsErase("pode apagar"))
        listOf("não", "não apaga", "pode deixar", "cancela").forEach { assertEquals(it, false, NoteParser.confirmsErase(it)) }
        assertEquals(null, NoteParser.confirmsErase("batata"))
    }

    @Test
    fun `o que nao e do bloco de notas`() {
        listOf("anote na agenda dentista amanhã às 10h", "me lembre de comprar leite amanhã às 10h", "marque dentista na quinta às 15h", "coloca Tempo Perdido",
            "coloca a música Anotações", "toca minha lista de reprodução", "apaga o alarme das 7", "tira o dentista da agenda", "cancela o dentista", "abra o WhatsApp",
            "me conte sobre o bloco econômico europeu", "leia minha agenda", "notícias de hoje", "o que eu tenho hoje", "apague o compromisso de amanhã", "escreva uma mensagem para a Ana",
            "aumenta o volume", "qual é a nota do filme Matrix",
        ).forEach { check(it, null) }
        assertTrue(CommandParser.parse("me mostre a lista de presidentes do Brasil", now, notes = false).let { it is Command.Unknown || it is Command.Search })
    }

    @Test
    fun `guarda, muda e apaga`() {
        val file = File.createTempFile("notas", ".tsv").apply { delete() }
        val notes = Notes(file)
        notes.add("", listOf("Trocar o óleo", "tab\te\nlinha", " "))
        notes.add("do mercado", listOf("Leite", "Ovos"))
        notes.add("de mercado", listOf("Pão de leite"))
        assertEquals(listOf("Trocar o óleo", "tab e linha"), notes.list("").map { it.text })
        assertEquals(listOf("Leite", "Ovos", "Pão de leite"), Notes(file).list("mercado").map { it.text })
        assertEquals(listOf("do mercado"), notes.lists())
        assertEquals(5, notes.all().map { it.id }.toSet().size)
        assertEquals("2 anotações:\nTrocar o óleo.\ntab e linha.\nLista do mercado, 3 itens:\nLeite.\nOvos.\nPão de leite.", Notes.describe(notes.all()))
        assertEquals(listOf("Leite"), Notes.match(notes.all(), "leite").map { it.text })
        assertEquals(listOf("Trocar o óleo"), Notes.match(notes.all(), "óleo").map { it.text })
        assertEquals(0, Notes.match(notes.all(), "de").size)
        notes.change(notes.list("")[0].id, "Trocar o pneu")
        notes.remove(notes.list("do mercado").take(2))
        assertEquals(listOf("Trocar o pneu", "tab e linha", "Pão de leite"), notes.all().map { it.text })
        notes.remove(notes.all())
        assertEquals(0, notes.all().size)
        file.delete()
    }
}

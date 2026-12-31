package app.assistente

import app.assistente.NoteOrder.Erase
import app.assistente.NoteOrder.Open
import app.assistente.NoteOrder.Read
import app.assistente.NoteOrder.Write
import app.assistente.NoteParser.HERE
import app.assistente.NoteParser.LAST
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesTest {
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0)

    private fun check(phrase: String, expected: NoteOrder?, vararg titles: String) =
        assertEquals(phrase, expected, (CommandParser.parse(phrase, now, titles = titles.toList()) as? Command.Note)?.order)

    @Test
    fun `nota rapida, so com texto`() {
        check("Anote comprar leite", Write(text = "Comprar leite"))
        check("Jarvis, por favor, anota aí: ligar para o João amanhã.", Write(text = "Ligar para o João amanhã"))
        check("Anote que o portão é 45-12, bloco B", Write(text = "O portão é 45-12, bloco B"))
        check("Escreva no bloco de notas: trocar o óleo do carro", Write(text = "Trocar o óleo do carro"))
        check("Anote pagar R$ 45,90 na padaria no meu bloco de notas", Write(text = "Pagar R$ 45,90 na padaria"))
        check("Abra o bloco de notas e escreva comprar leite", Write(text = "Comprar leite"))
        check("Crie uma nota: ideias para o presente", Write(text = "Ideias para o presente", new = true))
        check("nova nota comprar pilhas", Write(text = "Comprar pilhas", new = true))
        check("anote pagar a nota fiscal do carro", Write(text = "Pagar a nota fiscal do carro"))
        check("anote que o número está na nota fiscal", Write(text = "O número está na nota fiscal"))
    }

    @Test
    fun `nota com titulo`() {
        check("Crie uma nota chamada Viagem", Write("Viagem", new = true))
        check("crie uma nota com o título Viagem para Salvador", Write("Viagem para Salvador", new = true))
        check("faça uma nova nota sobre o aniversário da Ana", Write("Aniversário da Ana", new = true))
        check("Crie uma nota chamada Viagem: levar passaporte", Write("Viagem", "Levar passaporte", new = true))
        check("crie uma nota chamada viagem dizendo levar passaporte", Write("Viagem", "Levar passaporte", new = true))
        check("crie uma nota com título Viagem e texto levar passaporte, e meias", Write("Viagem", "Levar passaporte, e meias", new = true))
        check("crie uma lista de compras", Write("Lista de compras", new = true, list = true))
        check("crie uma lista de compras com leite e ovos", Write("Lista de compras", "Leite e ovos", new = true, list = true))
        assertEquals("Viagem", NoteParser.title("viagem"))
        assertEquals("Viagem de férias", NoteParser.title("o título é viagem de férias."))
        listOf("sem título", "não precisa", "não", "pode ser sem título").forEach { assertEquals(it, "", NoteParser.title(it)) }
        assertEquals(null, NoteParser.title("cancela"))
        assertEquals("Não esquecer", NoteParser.title("não esquecer"))
    }

    @Test
    fun `lista ou texto livre`() {
        fun list(title: String? = null, items: String? = null) = Write(title, items, new = true, list = true)
        listOf("crie uma lista", "Abra uma lista", "abre uma nova lista", "nova lista", "faça uma lista pra mim", "quero criar uma lista", "crie uma nota em formato de lista",
            "abra uma nota de lista", "crie para mim uma lista",
        ).forEach { check(it, list()) }
        listOf("crie uma nota", "Abra uma nota", "abra uma nova nota", "crie uma nota de texto", "abra uma nota de texto livre", "nota nova").forEach { check(it, Write(new = true)) }
        check("abra uma lista de compras", list("Lista de compras"))
        check("crie uma lista de tarefas da semana", list("Lista de tarefas da semana"))
        check("crie uma lista chamada Convidados", list("Convidados"))
        check("crie uma lista com o título Convidados com Ana e João", list("Convidados", "Ana e João"))
        check("crie uma lista para o churrasco", list("Lista para o churrasco"))
        check("crie uma lista de compras: leite, ovos e pão", list("Lista de compras", "Leite, ovos e pão"))
        check("crie uma lista de compras e anote leite e ovos", list("Lista de compras", "Leite e ovos"))
        check("crie uma lista com leite e ovos", list(null, "Leite e ovos"))
        check("abra uma nota chamada Discurso", Write("Discurso", new = true))
        check("crie uma nota de texto chamada Discurso", Write("Discurso", new = true))
        check("crie uma nota sobre textos antigos", Write("Textos antigos", new = true))
        check("abra a lista de compras", Open("Lista de compras"))
        check("abra a lista chamada convidados", Open("Lista de convidados"))
        check("leia a lista convidados", Read("Lista de convidados"), "Convidados")
        check("anote Ana e João na lista convidados", Write("Lista de convidados", "Ana e João"), "Convidados")
        check("tire o João da lista convidados", Erase("Lista de convidados", "João"), "Convidados")
        check("abra a lista telefônica", null)
        check("crie uma lista de reprodução", null)
    }

    @Test
    fun `cada nota guarda o seu tipo`() {
        val file = File.createTempFile("blocos", ".tsv")
        file.writeText("1\t1\tLista de compras\tLeite\n2\t2\tViagem\tMala\n")
        val notes = Notes(file)
        assertEquals("as antigas ganham o tipo pelo título", listOf(false, true), notes.all().map { it.list })
        val guests = notes.put("Convidados", "Ana\nJoão", list = true)
        val speech = notes.put("Convidados", "Olá a todos", list = false)
        assertTrue(Notes(file).get(guests.id)!!.list)
        assertTrue("mudar o texto não muda o tipo", notes.append(guests, listOf("Rui")).list)
        assertEquals("lista Convidados", guests.called)
        assertEquals("nota Convidados", speech.called)
        assertEquals(listOf(guests.id), notes.titled("Lista de convidados").map { it.id })
        assertEquals(listOf(speech.id), notes.titled("Convidados").map { it.id })
        assertEquals(2, notes.titled("Lista").size)
        assertEquals("• Ana\n• João", guests.shown)
        assertFalse(notes.put("Lista de compras", "", 1, list = false).list)
        assertEquals("Olá a todos. Boa noite", notes.extend(speech, "Boa noite").body)
        assertEquals("Tudo bem? Sim", notes.extend(notes.put("X", "Tudo bem?"), "Sim").body)
        file.delete()
    }

    @Test
    fun `apaga uma frase do texto livre`() {
        fun cut(body: String, said: String) = NoteEdit.find(Note(1, "", body, 0), said).single().let { NoteEdit.without(it, it.part) }
        val text = "Bom dia. Comprei tinta azul. Vou pintar a sala"
        assertEquals("Bom dia. Vou pintar a sala", cut(text, "tinta"))
        assertEquals("Comprei tinta azul. Vou pintar a sala", cut(text, "bom dia"))
        assertEquals("Bom dia. Comprei tinta azul.", cut(text, "pintar a sala"))
        assertEquals("Leite. Pão", cut("Leite, ovos. Pão", "ovos"))
        assertEquals("Oi. Ovos. Pão", cut("Oi. Leite, ovos. Pão", "leite"))
        assertEquals("Vou pintar a sala" to "Bom dia. Comprei tinta azul.", NoteEdit.line(Note(1, "", text, 0), -1))
        assertEquals("Bom dia." to "Comprei tinta azul. Vou pintar a sala", NoteEdit.line(Note(1, "", text, 0), 1))
        assertEquals("em uma lista, o item inteiro", "Sr. João" to "Ana", NoteEdit.line(Note(1, "", "Ana\nSr. João", 0, list = true), 2))
    }

    @Test
    fun `continuar uma nota`() {
        check("Anote levar passaporte na nota Viagem", Write("Viagem", "Levar passaporte"))
        check("adicione protetor solar na nota chamada viagem", Write("Viagem", "Protetor solar"))
        check("acrescente comprar pilhas na última nota", Write(LAST, "Comprar pilhas"))
        check("anote na nota viagem: levar passaporte", Write("Viagem", "Levar passaporte"))
        check("anote na nota viagem para salvador levar passaporte", Write("Viagem para salvador", "Levar passaporte"), "Viagem para Salvador", "Viagem")
        check("anote na nota viagem que o hotel é o Mar Azul", Write("Viagem", "O hotel é o Mar Azul"))
        check("escreva na nota viagem", Write("Viagem"))
        check("anote na nota viagem levar passaporte", Write("Viagem", "Levar passaporte"))
        check("Anote leite, ovos e pão na lista de compras", Write("Lista de compras", "Leite, ovos e pão"))
        check("coloque arroz na minha lista do mercado", Write("Lista do mercado", "Arroz"))
        check("adiciona café à lista de compras", Write("Lista de compras", "Café"))
        check("anote na lista de compras leite e ovos", Write("Lista de compras", "Leite e ovos"))
        check("anote na lista de compras leite", Write("Lista de compras", "Leite"))
        check("anote na lista de compras", Write("Lista de compras"))
        assertEquals(listOf("Leite", "Ovos", "Pão"), NoteParser.items("leite, ovos, e pão."))
    }

    @Test
    fun `ditar`() {
        listOf("anote", "Anote aí", "abra o bloco de notas e escreva", "escreva o que eu ditar", "Abra o bloco de notas e escreva o que eu ditar",
            "escreva no bloco de notas", "escreva no bloco de notas o que eu ditar", "quero ditar uma nota", "pode anotar uma coisa",
        ).forEach { check(it, Write()) }
        listOf("crie uma nota", "nova anotação", "criar uma nova nota", "faça uma nota").forEach { check(it, Write(new = true)) }
        listOf("pronto", "Só isso.", "é só", "terminei", "não", "pode parar", "chega", "acabou, obrigado").forEach { assertTrue(it, NoteParser.endsDictation(it)) }
        listOf("pronto socorro às 10", "comprar pão", "fim de semana na praia", "não esquecer o guarda-chuva").forEach { assertFalse(it, NoteParser.endsDictation(it)) }
    }

    @Test
    fun `ler e abrir`() {
        listOf("Leia minhas notas", "leia o bloco de notas", "recite os itens registrados", "o que eu anotei", "o que tem no bloco de notas", "minhas anotações",
            "me fale o que está escrito no bloco de notas", "leia todas as notas", "leia tudo o que eu anotei",
        ).forEach { check(it, Read()) }
        listOf("Quais são as minhas notas?", "quais notas eu tenho", "liste minhas notas", "quais são os títulos das minhas notas", "quantas notas eu tenho").forEach { check(it, NoteOrder.Titles) }
        check("Leia a nota Viagem", Read("Viagem"))
        check("leia a nota da viagem para Salvador", Read("Viagem para Salvador"))
        check("leia a nota Viagem em voz alta", Read("Viagem"))
        check("leia a nota Reunião das 10h", Read("Reunião das 10h"), "Reunião das 10h")
        check("o que está escrito na nota viagem", Read("Viagem"))
        check("leia a última nota", Read(LAST))
        check("leia a nota", Read(HERE))
        check("leia a lista de compras", Read("Lista de compras"))
        check("O que tem na lista do mercado?", Read("Lista do mercado"))
        check("lista de compras", Read("Lista de compras"))
        listOf("Abra o bloco de notas e recite os itens registrados", "abra o bloco de notas e leia para mim", "abra minhas notas e leia tudo").forEach { check(it, Read(open = true)) }
        check("abra a nota viagem e leia para mim", Read("Viagem", open = true))
        check("abra a lista de compras e leia os itens", Read("Lista de compras", open = true))
        check("Abra o bloco de notas", Open())
        check("abra a nota Viagem", Open("Viagem"))
        check("abra a lista de compras", Open("Lista de compras"))
    }

    @Test
    fun `apagar`() {
        check("apague a última nota", Erase(LAST))
        check("apague a nota viagem", Erase("Viagem"))
        check("apague a nota do leite", Erase("Leite"))
        check("apague a lista de compras", Erase("Lista de compras"))
        check("tire o leite da lista de compras", Erase("Lista de compras", "Leite"))
        check("apague protetor solar da nota viagem", Erase("Viagem", "Protetor solar"))
        check("apague o último item da lista de compras", Erase("Lista de compras", line = -1))
        check("limpe a lista de compras", Erase("Lista de compras", clear = true))
        check("limpe a nota viagem", Erase("Viagem", clear = true))
        check("apague tudo da nota viagem", Erase("Viagem", clear = true))
        listOf("apague todas as notas", "apague tudo do bloco de notas", "limpe o bloco de notas").forEach { check(it, Erase(all = true)) }
        check("apague a nota", Erase(HERE))
        assertEquals(true, NoteParser.confirmsErase("pode apagar"))
        listOf("não", "não apaga", "pode deixar", "cancela").forEach { assertEquals(it, false, NoteParser.confirmsErase(it)) }
        assertEquals(null, NoteParser.confirmsErase("batata"))
    }

    @Test
    fun `apagar dito de outros jeitos`() {
        listOf("remova leite da nota compras", "retire o leite da nota compras", "elimine o leite da nota compras", "apague o item leite da nota compras",
            "apague a palavra leite da nota compras", "remova a linha leite da nota compras", "apague a parte que fala do leite na nota compras",
            "apague da nota compras o leite", "na nota compras apague o leite", "abra a nota compras e apague o leite", "remova o leite da nota de compras",
            "gostaria que você removesse o leite da nota compras", "você pode remover o leite da nota compras pra mim", "Tira o leite da nota Compras, por favor.",
        ).forEach { check(it, Erase("Compras", "Leite"), "Compras", "Viagem") }
        listOf("preciso que você apague a nota compras", "pode apagar a nota compras pra mim", "apague a nota compras por favor", "apague a nota que se chama compras",
            "jogue fora a nota compras", "não quero mais a nota compras", "eu quero apagar a nota compras",
        ).forEach { check(it, Erase("Compras"), "Compras", "Viagem") }
        check("tire da lista de compras o leite", Erase("Lista de compras", "Leite"))
        check("apague leite e ovos da nota compras", Erase("Compras", "Leite e ovos"), "Compras")
        check("apague tudo que está na nota compras", Erase("Compras", clear = true), "Compras")
        check("apague a primeira linha da nota compras", Erase("Compras", line = 1), "Compras")
        check("remova o segundo item da nota compras", Erase("Compras", line = 2), "Compras")
        check("apague essa nota", Erase(HERE))
        check("remova o leite da minha nota", Erase(HERE, "Leite"))
        check("remova leite do bloco de notas", Erase(text = "Leite"))
        check("apague o que eu escrevi", Erase(LAST, line = -1))
        assertEquals(Erase(text = "Leite"), NoteParser.looseErase("remova o leite, por favor"))
        assertEquals(Erase(HERE, line = -1), NoteParser.looseErase("apague a última linha"))
        assertEquals(Erase(HERE, line = -1), NoteParser.looseErase("apague isso"))
        assertEquals(null, NoteParser.looseErase("que horas são"))
        listOf("apague isso", "apaga a última frase", "tira isso", "não, apaga isso").forEach { assertTrue(it, NoteParser.undoes(it)) }
        listOf("apagar o quadro da sala", "tirar o lixo", "remover os pontos na quinta").forEach { assertFalse(it, NoteParser.undoes(it)) }
        assertEquals(true, NoteParser.wantsWhole("a frase inteira", "leite"))
        assertEquals(false, NoteParser.wantsWhole("só leite", "leite"))
        assertEquals(null, NoteParser.wantsWhole("sim", "leite"))
    }

    @Test
    fun `tira so o pedaco pedido`() {
        fun note(body: String) = Note(1, "Compras", body, 0)
        fun cut(body: String, said: String, whole: Boolean = true) =
            NoteEdit.find(note(body), said).single().let { NoteEdit.without(it, if (whole) it.part else it.exact) }
        assertEquals("Ovos", cut("Leite\nOvos", "leite"))
        assertEquals("Leite, pão", cut("Leite, ovos, pão", "os ovos"))
        assertEquals("Leite e pão", cut("Leite, ovos e pão", "ovos"))
        assertEquals("Ovos e pão", cut("Leite, ovos e pão", "leite"))
        assertEquals("Leite, ovos", cut("Leite, ovos e pão", "pão"))
        assertEquals("Pão", cut("Leite, ovos e pão", "leite e ovos"))
        assertEquals("singular e plural", "Pão", cut("Ovos\nPão", "ovo"))
        assertEquals("Comprar para a Ana", cut("Comprar leite para a Ana", "leite", whole = false))
        assertFalse(NoteEdit.find(note("Comprar leite para a Ana"), "leite").single().sure)
        assertEquals("a linha exata ganha", "Pão de leite", cut("Leite\nPão de leite", "leite"))
        assertEquals(2, NoteEdit.find(note("Pão de leite\nDoce de leite"), "leite").size)
        assertEquals(0, NoteEdit.find(note("Leite"), "café").size)
        assertEquals("número não se confunde", 0, NoteEdit.find(note("Sala 12345"), "12346").size)
        assertEquals("Ovos" to "Leite\n\nPão", NoteEdit.line(note("Leite\n\nOvos\nPão"), 2))
        assertEquals("Pão", NoteEdit.line(note("Leite\nPão"), -1)!!.first)
        assertEquals(null, NoteEdit.line(note("Leite"), 3))
    }

    @Test
    fun `o que nao e do bloco de notas`() {
        listOf("anote na agenda dentista amanhã às 10h", "me lembre de comprar leite amanhã às 10h", "marque dentista na quinta às 15h", "coloca Tempo Perdido",
            "coloca a música Anotações", "toca minha lista de reprodução", "apaga o alarme das 7", "tira o dentista da agenda", "cancela o dentista", "abra o WhatsApp",
            "me conte sobre o bloco econômico europeu", "leia minha agenda", "notícias de hoje", "o que eu tenho hoje", "apague o compromisso de amanhã", "escreva uma mensagem para a Ana",
            "aumenta o volume", "qual é a nota do filme Matrix", "crie um alarme para as 7", "apague a luz",
        ).forEach { check(it, null) }
        assertTrue(CommandParser.parse("me mostre a lista de presidentes do Brasil", now, notes = false).let { it is Command.Unknown || it is Command.Search })
    }

    @Test
    fun `guarda titulo e corpo`() {
        val file = File.createTempFile("blocos", ".tsv").apply { delete() }
        val notes = Notes(file)
        val trip = notes.put("Viagem para Salvador", "Passaporte\n\n  C:\\novo\ttab")
        val list = notes.put("Lista de compras", "Leite\nPão de leite")
        val loose = notes.put("", "Trocar o óleo")
        assertEquals("Passaporte\n\n  C:\\novo\ttab", Notes(file).get(trip.id)!!.body)
        assertEquals(listOf(loose.id, list.id, trip.id), notes.all().map { it.id })
        assertEquals(trip.id, notes.append(trip, listOf("Protetor")).id)
        assertEquals("a mudada por último vem primeiro", trip.id, notes.all()[0].id)
        assertTrue(notes.get(trip.id)!!.body.endsWith("tab\nProtetor"))
        assertEquals(listOf(list.id), notes.titled("compras").map { it.id })
        assertEquals(listOf(trip.id), notes.titled("viagem").map { it.id })
        assertEquals(listOf(trip.id), notes.find(LAST).map { it.id })
        assertEquals(listOf(loose.id), notes.find("óleo").map { it.id })
        assertEquals(0, notes.find("dentista").size)
        assertEquals("nota Trocar o óleo", loose.called)
        assertEquals("lista de compras", list.called)
        assertEquals("Lista de compras:\nLeite.\nPão de leite.", Notes.describe(listOf(list)))
        assertEquals("2 notas.\nLista de compras:\nLeite.\nPão de leite.\nSem título:\nTrocar o óleo.", Notes.describe(listOf(list, loose)))
        assertEquals("Ideias, sem texto.", Notes.describe(listOf(notes.put("Ideias", ""))))
        notes.put("Compras do mês", "Arroz", list.id)
        assertEquals("Compras do mês", notes.get(list.id)!!.title)
        notes.remove(notes.all())
        assertEquals(0, notes.all().size)
        file.delete()
    }

    @Test
    fun `converte as listas da versao anterior`() {
        val folder = Files.createTempDirectory("app").toFile()
        File(folder, "notas.tsv").writeText("10\t\tTrocar o óleo\n11\tde compras\tLeite\n12\tde compras\tOvos\n13\t\tLigar para a Ana\n")
        File(folder, "leituras.tsv").writeText(
            "1\tde compras\t18:00\t12345\t\t2026-12-28T18:00\n2\t*\t08:00\t1234567\t\t2026-12-29T08:00\n3\t\t09:00\t1\t\t2027-01-04T09:00\n4\tdo nada\t09:00\t1\t\t2027-01-04T09:00\n",
        )
        repeat(2) { Notes.migrate(folder) }
        val notes = Notes(File(folder, "blocos.tsv"))
        assertEquals(setOf("" to "Trocar o óleo", "" to "Ligar para a Ana", "Lista de compras" to "Leite\nOvos"), notes.all().map { it.title to it.body }.toSet())
        assertFalse(File(folder, "notas.tsv").exists())
        val times = Recitals(File(folder, "leituras.tsv")).all()
        assertEquals("as soltas não passam a ler as outras", listOf(11L, null, 10L, 13L), times.map { it.note })
        assertEquals(4, times.map { it.id }.toSet().size)
        folder.deleteRecursively()
    }

    @Test
    fun `adicionar do jeito que a pessoa fala`() {
        val titles = listOf("Mercado", "Lista de compras")
        fun write(said: String) = (CommandParser.parse(said, now, titles = titles) as? Command.Note)?.order as? NoteOrder.Write
        listOf("na lista mercado adicione café", "na lista de mercado, coloque café", "abra a lista mercado e adicione café", "adicione café na lista mercado").forEach {
            assertEquals(it, "Café", write(it)?.text)
            assertTrue(it, write(it)?.note.orEmpty().contains("mercado", ignoreCase = true))
        }
        val loose = (CommandParser.parse("na lista mercado adicione café", now) as Command.Note).order as NoteOrder.Write
        assertEquals("Café", loose.text)
        assertEquals("abra", NoteOrder.Open("lista de mercado"), (CommandParser.parse("abra a lista mercado", now, titles = listOf("Lista mercado")) as Command.Note).order.let { order -> (order as NoteOrder.Open).copy(note = order.note?.lowercase()) })
        listOf("adicione itens na lista mercado", "adicione mais itens na lista de compras", "na lista mercado adicione novos itens").forEach {
            assertTrue(it, write(it) != null)
            assertEquals(it, null, write(it)?.text)
        }
        assertEquals(NoteOrder.Write(NoteParser.RECENT, "Feijão e arroz"), NoteParser.looseAdd("adicione feijão e arroz"))
        listOf("adicione dentista na agenda", "adicione essa música na fila", "o que é feijão", "adicione cinco minutos no timer").forEach { assertEquals(it, null, NoteParser.looseAdd(it)) }
        val erase = (CommandParser.parse("remova apague o feijão da lista mercado", now, titles = titles) as Command.Note).order as NoteOrder.Erase
        assertEquals("feijão", erase.text?.lowercase()?.removePrefix("o "))
        assertEquals("tira de bacon", ((CommandParser.parse("remova tira de bacon da lista mercado", now, titles = titles) as Command.Note).order as NoteOrder.Erase).text?.lowercase())
    }

    @Test
    fun `sim continua a pesquisa`() {
        listOf("sim", "quero", "pode ser", "claro", "quero sim", "é", "me conta").forEach { assertFalse(it, Ask.refuses(it)) }
        listOf("manda uma mensagem para a Ana", "qual é a minha senha do banco").forEach { assertTrue(it, Ask.refuses(it)) }
    }

    @Test
    fun `itens ditados ficam limpos`() {
        assertEquals(listOf("Leite", "Ovos", "Pão"), NoteParser.items("e leite, adicione ovos e coloque pão"))
        assertEquals(listOf("Escova"), NoteParser.items("escova"))
        listOf("cortar cabelo", "limpar a casa", "tirar o lixo", "leite", "não remova o leite").forEach { assertEquals(it, listOf(NoteParser.Step(false, it)), NoteParser.steps(it)) }
        val note = Note(1, "Mercado", "Leite\nPão integral\nOvos", 0, list = true)
        assertEquals(setOf("Leite", "Pão integral"), NoteEdit.items(note, "pão integral leite").toSet())
        assertEquals(emptyList<String>(), NoteEdit.items(note, "leite e café"))
    }

    @Test
    fun `corrige a lista no meio da frase`() {
        fun edit(body: String, said: String, recent: Int = 0, locked: Boolean = false) = NoteEdit.apply(Note(1, "Mercado", body, 0, list = true), NoteParser.steps(said), recent, locked)
        assertEquals("Arroz\nMaçã", edit("Arroz", "uva maçã remova a uva").body)
        assertEquals("Anotei e apaguei Uva. Ficou: Maçã.", edit("Arroz", "uva maçã remova a uva").tell())
        assertEquals("Maçã\nPera", edit("", "uva, maçã, remova a uva e adicione pera").body)
        assertEquals("Leite", edit("Leite\nOvos", "Remova os ovos").body)
        assertEquals("Leite", edit("Leite\nOvos\nPão", "remova ovos e pão").body)
        assertEquals("Leite", edit("Leite\nOvos\nPão", "remova os itens ovos pão da lista").body)
        assertEquals("Leite", edit("Leite\nOvos", "remova o último item").body)
        assertEquals("Leite", edit("Leite", "uva remova isso").body)
        // De um item antigo não corta só um pedaço.
        edit("Pão integral", "remova o pão").let { assertEquals("Pão integral", it.body); assertEquals("Não encontrei Pão na lista.", it.tell()) }
        // Com a tela bloqueada, só sai o que acabou de ser dito.
        edit("Leite", "remova o leite", locked = true).let { assertEquals("Leite", it.body); assertTrue(it.blocked) }
        assertEquals("Leite", edit("Leite\nOvos", "remova os ovos", recent = 1, locked = true).body)
        assertEquals("Não entendi o que apagar.", edit("Leite", "remova").tell())
    }

    @Test
    fun `sabe quando falam de uma nota que existe`() {
        val titles = listOf("Mercado", "Lista de compras")
        listOf("e leite da lista mercado", "café na lista de compras", "leite da lista de mercado").forEach { assertTrue(it, NoteParser.mentions(it, titles)) }
        listOf("quem está na lista de presidentes", "me explica o mercado financeiro", "o que é uma lista").forEach { assertFalse(it, NoteParser.mentions(it, titles)) }
    }

    @Test
    fun `adicionar e remover no mesmo pedido`() {
        val now = java.time.LocalDateTime.of(2026, 12, 31, 10, 0)
        fun parse(said: String) = NoteParser.parse(said, now, listOf("Mercado", "Lista de compras", "Ideias"))
        fun add(text: String) = NoteParser.Step(false, text)
        fun drop(text: String) = NoteParser.Step(true, text)
        mapOf(
            "na lista mercado adicione uva maçã pera a manga e remova o leite" to NoteOrder.Edit("lista mercado", listOf(add("uva maçã pera a manga"), drop("o leite"))),
            "apague na lista mercado leite ovos e adicione café sal apague isso" to NoteOrder.Edit("lista mercado", listOf(drop("leite ovos"), add("café sal"), drop("isso"))),
            "remova o leite e adicione café na lista de compras" to NoteOrder.Edit("lista compras", listOf(drop("o leite"), add("café"))),
            "adicione café e remova o leite" to NoteOrder.Edit(NoteParser.RECENT, listOf(add("café"), drop("o leite"))),
            "quero adicionar café e remover o leite na lista mercado" to NoteOrder.Edit("lista mercado", listOf(add("café"), drop("o leite"))),
            "adicione café e tire o leite" to NoteOrder.Edit(NoteParser.RECENT, listOf(add("café"), drop("o leite"))),
            "na lista feira adicione café e remova o leite" to NoteOrder.Edit("lista feira", listOf(add("café"), drop("o leite"))),
            "na lista mercado remova" to NoteOrder.Edit("lista mercado", listOf(drop(""))),
        ).forEach { (said, order) -> assertEquals(said, order, parse(said)) }
        // Um pedido só continua como antes, com a confirmação para apagar.
        assertTrue(parse("apague leite e ovos da lista mercado") is NoteOrder.Erase)
        assertTrue(parse("na lista mercado adicione leite") is NoteOrder.Write)
        assertTrue(parse("adicione lavar a louça e tirar o lixo na lista mercado") is NoteOrder.Write)
        assertTrue(NoteParser.mentions("na lista mercado faz favor", listOf("Mercado")))
    }

    @Test
    fun `no ditado o verbo incerto so vale para item que existe`() {
        val note = Note(1, "Casa", "Lixo\nLouça", 0, list = true)
        assertTrue(NoteParser.dictated(note, "tira a louça", emptyList()).single().drop)
        assertFalse(NoteParser.dictated(note, "tirar foto do gato", emptyList()).single().drop)
        assertEquals(listOf(NoteParser.Step(true, "a louça")), NoteParser.dictated(note, "na lista casa remova a louça", listOf("Casa")))
    }
}

package io.ocwatch.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/** Token colours for code, matching the terminal theme's roles. */
data class SyntaxColors(
    val text: Color,
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val function: Color,
    val type: Color,
    val operator: Color,
    val variable: Color,
    val punctuation: Color,
)

private val KW_JS = "abstract as async await break case catch class const continue debugger declare default delete do else enum export extends false finally for from function get if implements import in instanceof interface is keyof let module namespace new null of package private protected public readonly return satisfies set static super switch this throw true try type typeof undefined var void while with yield".split(' ').toSet()
private val KW_PY = "False None True and as assert async await break class continue def del elif else except finally for from global if import in is lambda match case nonlocal not or pass raise return try while with yield self".split(' ').toSet()
private val KW_KT = "abstract actual annotation as break by catch class companion const constructor continue crossinline data do else enum expect external false final finally for fun get if import in infix init inline inner interface internal is lateinit null object open operator out override package private protected public reified return sealed set super suspend this throw true try typealias val var vararg when where while new static void int long double float boolean char byte short extends implements instanceof switch case default synchronized volatile transient throws native".split(' ').toSet()
private val KW_GO = "break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var nil true false iota".split(' ').toSet()
private val KW_RS = "as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while".split(' ').toSet()
private val KW_C = "auto break case char const continue default do double else enum extern float for goto if inline int long register restrict return short signed sizeof static struct switch typedef union unsigned void volatile while class namespace template typename public private protected virtual override using new delete this nullptr true false try catch throw bool constexpr".split(' ').toSet()
private val KW_SH = "if then else elif fi for while until do done case esac in function return exit local export readonly declare unset shift source alias set true false".split(' ').toSet()
private val KW_SQL = "select from where and or not null is in like between join left right inner outer full on group by order having limit offset insert into values update set delete create table index view drop alter add column primary key foreign references unique default as distinct union all case when then else end exists with asc desc true false begin commit rollback".split(' ').toSet()
private val KW_GENERIC = KW_JS + KW_PY + KW_KT + KW_GO + KW_RS

private class Lang(val keywords: Set<String>, val lineComments: List<String>, val block: Pair<String, String>?, val caseInsensitive: Boolean = false, val hashStrings: Boolean = true)

private fun langFor(name: String): Lang? = when (name.lowercase().trim()) {
    "js", "jsx", "javascript", "ts", "tsx", "typescript", "mjs", "cjs" -> Lang(KW_JS, listOf("//"), "/*" to "*/")
    "py", "python", "python3" -> Lang(KW_PY, listOf("#"), null)
    "kt", "kotlin", "kts", "java", "scala", "groovy", "gradle", "swift", "dart", "cs", "csharp", "php" -> Lang(KW_KT, listOf("//"), "/*" to "*/")
    "go", "golang" -> Lang(KW_GO, listOf("//"), "/*" to "*/")
    "rs", "rust" -> Lang(KW_RS, listOf("//"), "/*" to "*/")
    "c", "h", "cpp", "cc", "cxx", "hpp", "c++", "objc", "glsl", "cuda" -> Lang(KW_C, listOf("//"), "/*" to "*/")
    "sh", "bash", "zsh", "shell", "fish", "console", "shellscript", "dockerfile", "makefile", "make" -> Lang(KW_SH, listOf("#"), null)
    "sql", "postgres", "mysql", "sqlite" -> Lang(KW_SQL, listOf("--"), "/*" to "*/", caseInsensitive = true)
    "yaml", "yml", "toml", "ini", "conf", "properties", "env" -> Lang(setOf("true", "false", "null", "yes", "no", "on", "off"), listOf("#"), null)
    "json", "jsonc", "json5" -> Lang(setOf("true", "false", "null"), listOf("//"), "/*" to "*/")
    "html", "xml", "svg", "vue", "svelte" -> Lang(emptySet(), emptyList(), "<!--" to "-->")
    "css", "scss", "less" -> Lang(setOf("important", "inherit", "initial", "none", "auto"), listOf("//"), "/*" to "*/")
    "lua" -> Lang("and break do else elseif end false for function goto if in local nil not or repeat return then true until while".split(' ').toSet(), listOf("--"), null)
    "rb", "ruby" -> Lang("alias and begin break case class def defined do else elsif end ensure false for if in module next nil not or redo rescue retry return self super then true undef unless until when while yield require".split(' ').toSet(), listOf("#"), null)
    "", "text", "txt", "plain", "plaintext", "output", "log" -> null
    else -> Lang(KW_GENERIC, listOf("//", "#"), "/*" to "*/")
}

fun languageForPath(path: String): String {
    val name = path.substringAfterLast('/').lowercase()
    return when {
        name == "dockerfile" || name == "makefile" -> name
        name.endsWith(".gradle.kts") -> "kotlin"
        else -> name.substringAfterLast('.', "")
    }
}

/** Colours a piece of code. Deliberately small: one pass, no grammar, good enough to read at a glance. */
fun highlightCode(code: String, language: String, c: SyntaxColors): AnnotatedString {
    val lang = langFor(language) ?: return AnnotatedString(code)
    if (language.lowercase() in setOf("diff", "patch")) return AnnotatedString(code)
    val markup = language.lowercase() in setOf("html", "xml", "svg", "vue", "svelte")
    val data = language.lowercase() in setOf("json", "jsonc", "json5", "yaml", "yml", "toml", "ini", "conf", "properties", "env")
    val shell = lang.keywords === KW_SH
    return buildAnnotatedString {
        val n = code.length
        var i = 0
        var lineStart = true // only whitespace so far on this line
        fun put(text: String, color: Color, italic: Boolean = false, bold: Boolean = false) {
            withStyle(SpanStyle(color = color, fontStyle = if (italic) FontStyle.Italic else null, fontWeight = if (bold) FontWeight.SemiBold else null)) { append(text) }
        }
        while (i < n) {
            val ch = code[i]
            // comments
            val lc = lang.lineComments.firstOrNull { code.startsWith(it, i) && !(it == "#" && shell && i > 0 && code[i - 1] == '$') }
            if (lc != null) {
                val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                put(code.substring(i, end), c.comment, italic = true); i = end; continue
            }
            if (lang.block != null && code.startsWith(lang.block.first, i)) {
                val end = code.indexOf(lang.block.second, i + lang.block.first.length).let { if (it < 0) n else it + lang.block.second.length }
                put(code.substring(i, end), c.comment, italic = true); i = end; continue
            }
            when {
                ch == '\n' -> { append(ch); i++; lineStart = true; continue }
                ch == '"' || ch == '\'' || ch == '`' -> {
                    val triple = code.startsWith("$ch$ch$ch", i)
                    val quote = if (triple) "$ch$ch$ch" else ch.toString()
                    var j = i + quote.length
                    while (j < n) {
                        if (code[j] == '\\' && !triple) { j += 2; continue }
                        if (code.startsWith(quote, j)) { j += quote.length; break }
                        if (code[j] == '\n' && !triple && ch != '`') break
                        j++
                    }
                    j = j.coerceAtMost(n)
                    val text = code.substring(i, j)
                    // "key": in JSON-like data reads better as a variable than as a string
                    val isKey = data && code.substring(j).trimStart(' ').startsWith(":")
                    put(text, if (isKey) c.variable else c.string)
                    i = j
                }
                ch.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit() && code[i - 1] != '_') -> {
                    var j = i + 1
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) j++
                    put(code.substring(i, j), c.number); i = j
                }
                ch == '$' && shell && i + 1 < n && (code[i + 1].isLetterOrDigit() || code[i + 1] == '{' || code[i + 1] == '_') -> {
                    var j = i + 1
                    if (code[j] == '{') { j = code.indexOf('}', j).let { if (it < 0) n else it + 1 } } else while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                    put(code.substring(i, j), c.variable); i = j
                }
                ch == '-' && shell && i + 1 < n && (i == 0 || code[i - 1].isWhitespace()) && (code[i + 1] == '-' || code[i + 1].isLetter()) -> {
                    var j = i + 1
                    while (j < n && !code[j].isWhitespace() && code[j] != '=') j++
                    put(code.substring(i, j), c.type); i = j
                }
                markup && ch == '<' -> {
                    var j = i + 1
                    if (j < n && code[j] == '/') j++
                    val nameStart = j
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == ':')) j++
                    put(code.substring(i, nameStart), c.punctuation)
                    put(code.substring(nameStart, j), c.keyword)
                    i = j
                }
                ch.isLetter() || ch == '_' || ch == '@' -> {
                    var j = i + 1
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '_' || (data && code[j] == '-') || (shell && code[j] == '-'))) j++
                    val word = code.substring(i, j)
                    val key = if (lang.caseInsensitive) word.lowercase() else word
                    val next = code.substring(j).trimStart(' ')
                    when {
                        key in lang.keywords -> put(word, c.keyword, italic = true)
                        ch == '@' -> put(word, c.type)
                        data && (next.startsWith(":") || next.startsWith("=")) && lineStart -> put(word, c.variable)
                        shell && lineStart -> put(word, c.function)
                        markup && next.startsWith("=") -> put(word, c.type)
                        j < n && code[j] == '(' -> put(word, c.function)
                        word[0].isUpperCase() && word.length > 1 && word.any { it.isLowerCase() } -> put(word, c.type)
                        word.length > 1 && word.all { it.isUpperCase() || it == '_' || it.isDigit() } -> put(word, c.number)
                        else -> put(word, c.text)
                    }
                    i = j
                }
                ch.isWhitespace() -> { append(ch); i++; continue }
                ch in "{}[]();,." -> { put(ch.toString(), c.punctuation); i++ }
                ch in "+-*/%=<>!&|^~?:" -> {
                    var j = i + 1
                    while (j < n && code[j] in "+-*/%=<>!&|^~?:") j++
                    put(code.substring(i, j), c.operator); i = j
                }
                else -> { put(ch.toString(), c.text); i++ }
            }
            lineStart = false
        }
    }
}

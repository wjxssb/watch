package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.net.get
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * What the conversation says of commands, calls and errors. OpenCode's own records are for the model and for whoever is
 * looking into a fault: ids, paths, whole scripts, stack traces. The conversation says what happened in a few words, and
 * the record itself stays one tap away, on the call's or the note's own page (the user, 2026-12-21).
 *
 * How a call or a turn ended goes by OpenCode's codes (`error.code`, `metadata.failure`), from Core's session/stop.ts.
 * An OpenCode without them, and what it wrote down before it had them, is read by its fixed sentences.
 */

// ------------------------------------------------------------------ calls

/** How a call that brought nothing back ended. Only [Failed] is a fault. */
enum class CallEnd(val words: String) {
    NotApproved("Not approved"),
    Dismissed("Dismissed"),
    /** Nobody was there to answer: the app asking went away, or the time ran out. */
    NoAnswer("No answer"),
    Stopped("Stopped"),
    Failed("Failed"),
}

/** The ends that are the reason the turn ended too: the call says it, and the turn need not say it again. */
internal val CallEnd.endsTurn: Boolean get() = this == CallEnd.NotApproved || this == CallEnd.Dismissed || this == CallEnd.NoAnswer

private val CALL_CODES = mapOf(
    "user_declined" to CallEnd.NotApproved, "declined" to CallEnd.NotApproved,
    "question_dismissed" to CallEnd.Dismissed,
    "session_disconnected" to CallEnd.NoAnswer, "client_timeout" to CallEnd.NoAnswer,
    "turn_stopped" to CallEnd.Stopped, "server_shutdown" to CallEnd.Stopped,
    "tool_interrupted" to CallEnd.Stopped, "step_interrupted" to CallEnd.Stopped,
)

private val CALL_SENTENCES = mapOf(
    "The user declined this tool call" to CallEnd.NotApproved,
    "The user dismissed this question" to CallEnd.Dismissed,
    "Interaction cancelled because the location shut down" to CallEnd.Stopped,
    "Tool execution interrupted" to CallEnd.Stopped,
    "Command cancelled" to CallEnd.Stopped,
)

/** How [p] ended, or null while it goes on and when it worked. */
fun callEnd(p: Part): CallEnd? {
    if (p.status != "error") return null
    CALL_CODES[p.failure["code"].text]?.let { return it }
    val kind = p.metadata.path("failure", "kind").text
    CALL_CODES[p.metadata.path("failure", "code").text]?.let { return it }
    CALL_SENTENCES[p.error.trim()]?.let { return it }
    return if (kind == "interrupted") CallEnd.Stopped else CallEnd.Failed
}

// ------------------------------------------------------------------ turns

/** How a turn ended when it did not simply finish, from the least to the most there is to say. */
enum class TurnEnd { Stopped, Failed, Paused }

/** A turn's end as the conversation says it. */
data class Ending(val end: TurnEnd, val words: String)

private const val PAUSE_SENTENCE = "Automatic recovery paused"

/** What [m] (a step that failed, or the turn's own end) says of how the turn ended; null when it went well. */
fun endingOf(m: Msg): Ending? {
    val j = m.json
    val e = j["error"].obj
    if (m.type == "idle") {
        val outcome = j["outcome"].text
        if (outcome == "succeeded") return null
        if (outcome == "interrupted") return Ending(TurnEnd.Stopped, "Stopped")
    } else if (e == null) return null
    val code = e["code"].text
    val message = e["message"].text
    return when {
        code == "recovery_paused" || (code.isEmpty() && message.startsWith(PAUSE_SENTENCE)) -> Ending(TurnEnd.Paused, "Paused, needs a look")
        CALL_CODES.containsKey(code) || (e["type"].text == "aborted" && (message == "Step interrupted" || CALL_SENTENCES.containsKey(message))) -> Ending(TurnEnd.Stopped, "Stopped")
        else -> Ending(TurnEnd.Failed, briefError(e))
    }
}

/** An error in a few words, by what kind of thing went wrong; else its own first line, made [plain]. */
fun briefError(e: JsonObject?): String {
    val type = e["type"].text
    val message = e["message"].text
    val known = when {
        type == "provider.rate-limit" || type == "provider.quota" ->
            "Usage limit reached" + (re("reset at \\d{4}-(\\d{2}-\\d{2}) (\\d{2}:\\d{2})").find(message)?.let { ", back ${it.groupValues[1]} ${it.groupValues[2]}" } ?: "")
        type == "provider.auth" -> "The model needs signing in"
        type == "provider.transport" -> "Lost the model"
        type == "provider.no-route" -> "Model unavailable"
        type == "provider.internal" && message.contains("gaming_mode") -> "Model off while gaming"
        type == "provider.internal" -> "The model had a fault"
        type == "provider.invalid-output" -> "The model broke off"
        type == "provider.content-filter" -> "Blocked by the provider"
        type.startsWith("compaction.") -> "The context is full"
        type == "request.incomplete" -> "Stopped with work left"
        type == "reasoning.loop" -> "Stopped a thinking loop"
        e["code"].text == "recovery_exhausted" -> "Could not pick up again"
        else -> ""
    }
    return known.ifEmpty { plain(errorLine(message, 1000)).take(BRIEF_MAX) }.ifEmpty { "Failed" }
}

private const val BRIEF_MAX = 140

/** Why call [p] failed, in a few words; empty when its record says nothing a person can read. */
fun briefCallError(p: Part): String {
    val line = errorLine(p.error, 1000)
    re("HTTP (\\d{3})(?: ([A-Z][A-Za-z' -]*?))?(?= for |[.,]|$)").find(line)?.let { return (it.groupValues[1] + " " + it.groupValues[2]).trim() }
    re("^Could not find oldString in (.+?)\\. ").find(line)?.let { return fileName(it.groupValues[1]) + " reads differently" }
    return when (p.metadata.path("failure", "kind").text) {
        "invalid_arguments" -> "Wrong arguments"
        "timeout" -> "Timed out"
        "stale_state" -> "Out of date, to be read again"
        "refused_guard", "refused_policy" -> "Held back"
        else -> when {
            line.startsWith("Permission denied") -> "Not allowed"
            line.startsWith("Safety guard") -> "Held back"
            line.startsWith("Invalid arguments for tool") -> "Wrong arguments"
            line.endsWith("timed out") -> "Timed out"
            else -> plain(line).take(BRIEF_MAX)
        }
    }
}

// ------------------------------------------------------------------ words

/** With a digit, or too long for a word: not the "run_server" of a file's name. */
private val IDS = Regex("\\b(?:(?:call|ses|msg|evt|prt|per|frm|que|prj|sh|shl|job|tool|toolu|req|run|pty|bash)_(?:(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{6,}|[A-Za-z0-9]{16,})|[a-z]{2,8}_(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{10,})\\b")
private val HASHES = Regex("\\b(?=[0-9a-f]*\\d)(?=[0-9a-f]*[a-f])[0-9a-f]{12,}\\b")
private val ASSIGNED = Regex("(?<![\\w-])[A-Za-z_][A-Za-z0-9_]*=(?:\"[^\"]*\"|'[^']*'|[^\\s`,;)]+)")
private val URLS = Regex("\\bhttps?://([^/\\s)\"'`]+)[^\\s)\"'`]*")
private val PATHS = Regex("(?<![\\w:/.])(?:~|\\.{1,2})?/(?:[^\\s/:\"'`,;()<>|]+/)*[^\\s/:\"'`,;()<>|]+/?")
/** A path from somewhere inside a project, with folders enough to be one ("src/a/b.ts", not "and/or"). */
private val INNER_PATHS = Regex("(?<![\\w:/.])(?:[\\w.@+-]+/){2,}[\\w.@+-]+")
private val CODE_PREFIX = Regex("^(?:[A-Z][A-Z0-9]*_[A-Z0-9_]+|[a-z]+(?:-[a-z]+)+):\\s*")
private val EMPTY_MARKS = Regex("`\\s*`|\"\\s*\"|'\\s*'|\\(\\s*[,;:]?\\s*\\)|\\[\\s*]")

/**
 * [text] as it may stand in a conversation: ids, hashes and assignments out, a path as its last name, a link as its
 * site, a leading machine code gone. Empty when nothing readable is left.
 */
fun plain(text: String): String {
    var s = text.trim()
    repeat(3) { s = CODE_PREFIX.replace(s, "") }
    s = URLS.replace(s) { it.groupValues[1] }
    s = ASSIGNED.replace(s, "")
    s = PATHS.replace(s) { m -> m.value.trimEnd('/').substringAfterLast('/').let { n -> if (IDS.matches(n) || HASHES.matches(n)) "" else n } }
    s = INNER_PATHS.replace(s) { it.value.substringAfterLast('/') }
    s = closed(HASHES.replace(IDS.replace(s, ""), ""))
    // "Cause([Die(Error: ACP_…)])" and the like: marks and capitals, nothing to read.
    val words = re("\\p{L}[\\p{L}'’]*").findAll(s).map { it.value }.toList()
    return if (words.any { w -> w.length > 2 && w.drop(1).any { it.isLowerCase() || it.code > 0x2E80 } } && !s.startsWith("Cause(")) s else ""
}

/** A message of the PC's without the ids it names ("Session not found: ses_…"); the rest of it as it is. */
fun withoutIds(message: String): String = if (IDS.containsMatchIn(message)) closed(IDS.replace(message, "")) else message

/** [text], from which words were taken out, without the marks and gaps they leave. */
private fun closed(text: String): String {
    var s = text
    repeat(2) { s = EMPTY_MARKS.replace(s, "") }
    return s.replace(re("\\(\\s*[,;]\\s*"), "(").replace(re("\\s+([,.;:)])"), "$1").replace(re("\\s{2,}"), " ").trim().trimEnd(':', ',', ';').trim()
}

/** The last name of a path, for a line of the conversation; the whole of it is on the call's own page. */
fun fileName(path: String): String = path.trim().trimEnd('/').substringAfterLast('/')

/** The site of a link. */
fun siteOf(url: String): String = url.trim().substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@').removePrefix("www.")

// --------------------------------------------------------------- commands

/** Words that only get a command ready: the title is the first command that does something. */
private val PREPARE = setOf(
    "cd", "export", "set", "source", ".", "echo", "printf", "sleep", "true", ":", "mkdir", "touch", "test", "[", "[[", "pwd", "date", "read", "wait", "trap",
    "unset", "shopt", "ulimit", "umask", "local", "return", "exit", "pushd", "popd", "alias", "declare", "let", "break", "continue", "which", "type", "false",
)
private val KEYWORDS = setOf("if", "then", "else", "elif", "fi", "while", "until", "do", "done", "!", "{", "}", "time", "command", "exec", "nohup", "setsid", "stdbuf", "sudo", "doas", "env", "nice", "ionice", "timeout", "xargs")
private val SUBCOMMANDS = setOf(
    "git", "npm", "pnpm", "yarn", "bun", "cargo", "go", "docker", "podman", "kubectl", "systemctl", "gh", "adb", "uv", "pip", "apt", "apt-get", "flatpak", "snap",
    "brew", "make", "gradle", "gradlew", "tmux", "ollama", "claude", "opencode", "nmcli", "busctl", "loginctl", "helm", "terraform", "dotnet", "mvn", "conda", "ip", "nvidia-smi",
)
private val SHELL_LANGS = setOf("python", "node", "deno", "ruby", "perl", "php", "bash", "sh", "zsh")

/** Everyday commands, said as what they do. A `%` takes the file's name (or falls back to the words after `|`). */
private val PLAIN_WORDS = mapOf(
    "ls" to "List files", "tree" to "List files", "eza" to "List files", "find" to "Find files", "fd" to "Find files", "locate" to "Find files",
    "grep" to "Search files", "rg" to "Search files", "ugrep" to "Search files", "ag" to "Search files", "zgrep" to "Search files",
    "cat" to "Read %|Read a file", "bat" to "Read %|Read a file", "head" to "Read %|Read a file", "tail" to "Read %|Read a file", "less" to "Read %|Read a file", "nl" to "Read %|Read a file",
    "sed" to "Read %|Read a file", "awk" to "Read %|Read a file", "wc" to "Count lines", "stat" to "Look at %|Look at a file", "file" to "Look at %|Look at a file", "diff" to "Compare files", "cmp" to "Compare files",
    "sha256sum" to "Check a hash", "md5sum" to "Check a hash", "jq" to "Read data", "sqlite3" to "Read a database", "psql" to "Read a database",
    "cp" to "Copy files", "mv" to "Move files", "rm" to "Delete files", "rmdir" to "Delete files", "ln" to "Link files", "chmod" to "Set permissions", "chown" to "Set permissions",
    "tar" to "Pack files", "zip" to "Pack files", "unzip" to "Unpack files", "7z" to "Pack files", "mktemp" to "Make a folder", "mkdir" to "Make a folder", "touch" to "Make a file", "tee" to "Write a file",
    "ps" to "Check processes", "pgrep" to "Check processes", "top" to "Check processes", "htop" to "Check processes", "kill" to "End a process", "pkill" to "End a process", "killall" to "End a process",
    "ss" to "Check ports", "netstat" to "Check ports", "lsof" to "Check ports", "nc" to "Check a port", "ping" to "Ping", "nmap" to "Scan the network",
    "df" to "Check the disk", "du" to "Check the disk", "free" to "Check memory", "journalctl" to "Read the log", "dmesg" to "Read the log",
    "sleep" to "Wait", "date" to "Check the time", "uname" to "Check the system", "which" to "Look for a program", "type" to "Look for a program", "id" to "Check the user",
    "echo" to "Print", "printf" to "Print", "cd" to "Open a folder", "ffmpeg" to "Convert media", "ffprobe" to "Look at media",
)

/** The longest a command's title gets; one line of the dial. */
private const val TITLE_MAX = 30

/**
 * What a command does, in a few words: "git status", "adb install", "python serve.py", "ssh deb", "Search files". Never
 * its paths, assignments, flags or the script it carries.
 */
fun commandTitle(command: String): String {
    val vars = HashMap<String, String>()
    var ready = ""
    for (words in simpleCommands(command.take(4000))) {
        val (title, prepares) = titleOf(words, vars) ?: continue
        if (!prepares) return title.take(TITLE_MAX)
        if (ready.isEmpty()) ready = title
    }
    return ready.take(TITLE_MAX).ifEmpty { "Command" }
}

/** One simple command's title, and whether it only gets the next one ready; null when it is assignments and keywords only. */
private fun titleOf(all: List<String>, vars: MutableMap<String, String>): Pair<String, Boolean>? {
    var words = all
    while (words.isNotEmpty()) {
        val w = words.first()
        val eq = w.indexOf('=')
        if (eq > 0 && w.take(eq).trimEnd('+').all { it.isLetterOrDigit() || it == '_' }) { vars[w.take(eq)] = w.drop(eq + 1); words = words.drop(1); continue }
        if (w == "for" || w == "case" || w == "select" || w == "function") return null
        if (w !in KEYWORDS) break
        words = words.drop(1)
        // What a wrapper takes for itself: flags, a time ("timeout 30"), a number ("nice -n 10").
        if (w !in setOf("if", "then", "else", "elif", "while", "until", "do", "!", "{")) words = words.dropWhile { it.startsWith("-") || it.matches(re("\\d+(\\.\\d+)?[smhd]?")) }
    }
    val first = words.firstOrNull() ?: return null
    val named = re("^\\$\\{?([A-Za-z_][A-Za-z0-9_]*)\\}?(.*)$").find(first)?.let { m ->
        val tail = m.groupValues[2]
        // A variable can hold the program with its first arguments ("$ADB" = "adb -s emulator-5554").
        if (tail.isNotEmpty()) tail else vars[m.groupValues[1]]?.takeIf { !it.startsWith("$") } ?: m.groupValues[1].lowercase()
    } ?: first
    if (named.contains(' ') && first.startsWith("$")) return titleOf(named.split(' ').filter { it.isNotEmpty() } + words.drop(1), HashMap())
    var prog = fileName(named).trim('"', '\'')
    if (prog.isEmpty() || prog.any { it in "$`(){}*?" }) return null
    prog = prog.replace(re("^(python|pip|node|ruby|perl|php)[0-9.]+$"), "$1").removeSuffix(".exe")
    val args = words.drop(1)
    val names = args.filter { !it.startsWith("-") }
    fun said(s: String) = s.trim() to (prog in PREPARE)
    fun word(s: String?) = s?.takeIf { it.matches(re("[A-Za-z][A-Za-z0-9:._-]{0,24}")) }.orEmpty()
    fun file(s: String?) = s?.let { fileName(it) }?.takeIf { it.isNotEmpty() && it.length <= 24 && it.none { c -> c in "$`*?{}()<>=|\\\"' " } }.orEmpty()
    return when {
        prog in SHELL_LANGS -> {
            val module = args.indexOf("-m").takeIf { it >= 0 }?.let { word(args.getOrNull(it + 1)?.substringBefore('.')) }.orEmpty()
            val inline = args.any { it == "-c" || it == "-e" || it == "-" || it == "-s" || it == "-lc" }
            said("$prog " + when { module.isNotEmpty() -> module; args.contains("--test") -> "test"; inline -> "script"; else -> file(names.firstOrNull()) })
        }
        prog == "ssh" || prog == "scp" || prog == "rsync" || prog == "sftp" -> {
            val plainArgs = ArrayList<String>()
            var skip = false
            for (a in args) when { skip -> skip = false; a.matches(re("-[oipPlFJLRDSe]")) -> skip = true; a.startsWith("-") -> Unit; else -> plainArgs.add(a) }
            val host = (if (prog == "ssh" || prog == "sftp") plainArgs.firstOrNull() else plainArgs.firstOrNull { it.contains(':') })?.substringBefore(':')?.substringAfterLast('@').orEmpty()
            said((if (prog == "ssh" || prog == "sftp") prog else "Copy to") + " " + word(host).ifEmpty { if (prog == "ssh" || prog == "sftp") "" else "another PC" })
        }
        prog == "curl" || prog == "wget" -> said("Fetch " + names.firstOrNull { it.contains("://") }?.let { siteOf(it) }?.takeIf { it.length <= 24 && it.none { c -> c in "\$`{}" } }.orEmpty().let {
            if (it.isEmpty()) "a page" else if (it.startsWith("localhost") || it.startsWith("[") || it.matches(re("[0-9.]+(:\\d+)?"))) "a local page" else it
        })
        prog == "sed" && args.any { it.startsWith("-i") } -> said("Edit " + file(names.lastOrNull()).ifEmpty { "a file" })
        prog == "cat" && names.isEmpty() -> said("Write a file")
        prog == "cmake" -> said(if (args.contains("--build")) "cmake build" else "cmake")
        prog in PLAIN_WORDS -> {
            val (with, without) = PLAIN_WORDS.getValue(prog).let { it.substringBefore('|') to it.substringAfter('|') }
            // The file is the last name given; a program's own text before it ('s/a/b/') never is.
            val name = names.drop(if (prog == "sed" || prog == "awk") 1 else 0).lastOrNull()?.let { file(it) }.orEmpty()
            said(if (!with.contains('%')) with else if (name.isEmpty()) without else with.replace("%", name))
        }
        prog in SUBCOMMANDS -> {
            val rest = ArrayList<String>()
            var skip = false
            for (a in args) when { skip -> skip = false; a == "-C" || a == "-c" || a == "-s" || a == "-H" || a == "--cwd" || a == "-n" && prog == "kubectl" -> skip = true; a.startsWith("-") -> Unit; else -> rest.add(a) }
            val sub = word(rest.firstOrNull()?.substringAfterLast(':'))
            val next = when (sub) {
                "run", "pip", "exec", "x", "compose" -> file(rest.getOrNull(1)?.substringAfterLast(':'))
                "restart", "start", "stop", "status", "enable", "disable" -> if (prog == "systemctl") file(rest.getOrNull(1)?.removeSuffix(".service")) else ""
                else -> ""
            }
            said("$prog $sub $next")
        }
        else -> said(prog)
    }.let { (t, p) -> t.replace(re("\\s+"), " ") to p }
}

/** [text] cut into simple commands, each its words with the quotes off. Heredoc bodies, comments and redirections are left out. */
internal fun simpleCommands(text: String): List<List<String>> {
    val out = ArrayList<List<String>>()
    var words = ArrayList<String>()
    val word = StringBuilder()
    var inWord = false
    var skipTarget = false
    val docs = ArrayDeque<String>()
    fun endWord() {
        if (inWord) { if (skipTarget) skipTarget = false else words.add(word.toString()) }
        word.setLength(0)
        inWord = false
    }
    fun endCommand() {
        endWord()
        skipTarget = false
        if (words.isNotEmpty()) out.add(words)
        words = ArrayList()
    }
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        when {
            c == '\\' && i + 1 < n -> { if (text[i + 1] != '\n') { word.append(text[i + 1]); inWord = true }; i += 2; continue }
            c == '\'' -> { val e = text.indexOf('\'', i + 1).let { if (it < 0) n else it }; word.append(text, i + 1, e); inWord = true; i = e + 1; continue }
            c == '"' -> {
                inWord = true
                i++
                var depth = 0
                while (i < n && (text[i] != '"' || depth > 0)) {
                    if (text[i] == '\\' && i + 1 < n) i++
                    else if (text[i] == '$' && i + 1 < n && text[i + 1] == '(') depth++
                    else if (text[i] == ')' && depth > 0) depth--
                    word.append(text[i])
                    i++
                }
                i++
                continue
            }
            c == '$' && i + 1 < n && text[i + 1] == '(' -> {      // a command inside a word: part of the word, not read
                var depth = 0
                while (i < n) { if (text[i] == '(') depth++ else if (text[i] == ')') { depth--; if (depth == 0) { i++; break } }; word.append(text[i]); i++ }
                inWord = true
                continue
            }
            c == '#' && !inWord -> { while (i < n && text[i] != '\n') i++; continue }
            c == '<' && text.startsWith("<<", i) && !text.startsWith("<<<", i) -> {
                endWord()
                val m = re("<<-?\\s*(['\"]?)([A-Za-z_][A-Za-z0-9_]*)\\1").matchAt(text, i)
                if (m != null) { docs.addLast(m.groupValues[2]); i += m.value.length } else i += 2
                continue
            }
            c == '>' || c == '<' -> {
                if (word.isNotEmpty() && word.all { it.isDigit() }) { word.setLength(0); inWord = false }      // 2>
                endWord()
                while (i < n && (text[i] == '>' || text[i] == '<')) i++
                if (i < n && text[i] == '&') { i++; while (i < n && (text[i].isDigit() || text[i] == '-')) i++ } else skipTarget = true
                continue
            }
            c == '\n' -> {
                endCommand()
                i++
                while (docs.isNotEmpty()) {
                    val end = docs.removeFirst()
                    while (i < n) { val e = text.indexOf('\n', i).let { if (it < 0) n else it }; val line = text.substring(i, e).trim(); i = minOf(n, e + 1); if (line == end) break }
                }
                continue
            }
            c == ';' || c == '&' || c == '|' || c == '(' || c == ')' -> endCommand()
            c.isWhitespace() -> endWord()
            else -> { word.append(c); inWord = true }
        }
        i++
    }
    endCommand()
    return out
}

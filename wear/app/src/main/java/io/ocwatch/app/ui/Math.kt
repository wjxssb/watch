package io.ocwatch.app.ui

/**
 * TeX maths as one readable line of Unicode, for a dial with no room for two-dimensional typesetting.
 *
 * A small recursive parser rather than a pile of regexes, so nesting works (fractions in roots in
 * subscripts) and nothing is left behind as a stray backslash or brace. Scripts become real superscript and
 * subscript characters when every character has one; otherwise they stay on the baseline as `^(…)` / `_(…)`,
 * never on a row of their own. Every symbol produced here is covered by the system font or the two maths
 * fonts bundled with the app (see Theme.kt), so nothing turns into an empty box.
 */
object TexMath {

    fun toUnicode(src: String): String {
        val p = Parser(src.replace("\r", ""))
        val out = p.parseUntil(null)
        return tidy(out)
    }

    private const val SCRIPT_CHARS = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁⱽᵂᵝᵞᵟᶿᶥᵠᵡ₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓᵦᵧᵨᵩᵪ′"

    private fun tidy(s: String): String = s
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("(?<=[^,;:\\s]) +(?=[$SCRIPT_CHARS^_])"), "") // "sin ²θ" → "sin²θ", "lim _(x→0)" → "lim_(x→0)"
        .replace(Regex("(?<=[A-Za-z]) +\\("), "(") // "softmax (z)" → "softmax(z)"
        .replace(Regex("\\[ +"), "[").replace(Regex(" +\\]"), "]")
        .replace(Regex(" *\\n *"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .replace(Regex("\\( +"), "(").replace(Regex(" +\\)"), ")")
        .trim()

    // ------------------------------------------------------------------ symbols

    private val SYMBOLS: Map<String, String> = buildMap {
        // Greek
        putAll(
            mapOf(
                "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ϵ", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
                "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ", "varkappa" to "ϰ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
                "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ",
                "upsilon" to "υ", "phi" to "ϕ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω", "digamma" to "ϝ",
                "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
                "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω", "varGamma" to "Γ", "varDelta" to "Δ", "varTheta" to "Θ", "varLambda" to "Λ",
                "varXi" to "Ξ", "varPi" to "Π", "varSigma" to "Σ", "varUpsilon" to "Υ", "varPhi" to "Φ", "varPsi" to "Ψ", "varOmega" to "Ω",
            ),
        )
        // binary operators and relations
        putAll(
            mapOf(
                "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "mp" to "∓", "ast" to "∗", "star" to "⋆", "circ" to "∘", "bullet" to "∙",
                "oplus" to "⊕", "ominus" to "⊖", "otimes" to "⊗", "oslash" to "⊘", "odot" to "⊙", "dagger" to "†", "ddagger" to "‡",
                "cup" to "∪", "cap" to "∩", "sqcup" to "⊔", "sqcap" to "⊓", "uplus" to "⊎", "vee" to "∨", "wedge" to "∧", "lor" to "∨", "land" to "∧",
                "setminus" to "∖", "smallsetminus" to "∖", "wr" to "≀", "diamond" to "⋄", "triangle" to "△", "bigtriangleup" to "△", "bigtriangledown" to "▽",
                "lhd" to "⊲", "rhd" to "⊳", "unlhd" to "⊴", "unrhd" to "⊵", "amalg" to "⨿", "cdotp" to "·", "ltimes" to "⋉", "rtimes" to "⋊", "bowtie" to "⋈",
                "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "leqslant" to "⩽", "geqslant" to "⩾", "neq" to "≠", "ne" to "≠",
                "ll" to "≪", "gg" to "≫", "lll" to "⋘", "ggg" to "⋙", "approx" to "≈", "approxeq" to "≊", "equiv" to "≡", "sim" to "∼",
                "simeq" to "≃", "cong" to "≅", "ncong" to "≇", "propto" to "∝", "asymp" to "≍", "doteq" to "≐", "triangleq" to "≜", "coloneqq" to "≔",
                "coloneq" to "≔", "eqqcolon" to "≕", "prec" to "≺", "succ" to "≻", "preceq" to "⪯", "succeq" to "⪰", "nless" to "≮", "ngtr" to "≯",
                "nleq" to "≰", "ngeq" to "≱", "lesssim" to "≲", "gtrsim" to "≳", "lessgtr" to "≶",
                "in" to "∈", "notin" to "∉", "ni" to "∋", "owns" to "∋", "subset" to "⊂", "supset" to "⊃", "subseteq" to "⊆", "supseteq" to "⊇",
                "subsetneq" to "⊊", "supsetneq" to "⊋", "nsubseteq" to "⊈", "nsupseteq" to "⊉", "sqsubseteq" to "⊑", "sqsupseteq" to "⊒",
                "perp" to "⊥", "parallel" to "∥", "nparallel" to "∦", "mid" to "∣", "nmid" to "∤", "vdash" to "⊢", "dashv" to "⊣", "models" to "⊨",
                "vDash" to "⊨", "Vdash" to "⊩", "nvdash" to "⊬", "smile" to "⌣", "frown" to "⌢", "between" to "≬",
            ),
        )
        // arrows
        putAll(
            mapOf(
                "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←", "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
                "Leftrightarrow" to "⇔", "implies" to "⟹", "impliedby" to "⟸", "iff" to "⟺", "longrightarrow" to "⟶", "longleftarrow" to "⟵",
                "longleftrightarrow" to "⟷", "Longrightarrow" to "⟹", "Longleftarrow" to "⟸", "Longleftrightarrow" to "⟺", "mapsto" to "↦",
                "longmapsto" to "⟼", "hookrightarrow" to "↪", "hookleftarrow" to "↩", "uparrow" to "↑", "downarrow" to "↓", "updownarrow" to "↕",
                "Uparrow" to "⇑", "Downarrow" to "⇓", "nearrow" to "↗", "searrow" to "↘", "swarrow" to "↙", "nwarrow" to "↖",
                "rightleftharpoons" to "⇌", "leftrightharpoons" to "⇋", "rightharpoonup" to "⇀", "leftharpoonup" to "↼", "rightrightarrows" to "⇉",
                "leftleftarrows" to "⇇", "twoheadrightarrow" to "↠", "rightarrowtail" to "↣", "leadsto" to "⇝", "circlearrowright" to "↻",
                "circlearrowleft" to "↺", "nrightarrow" to "↛", "nleftarrow" to "↚", "nRightarrow" to "⇏", "nLeftrightarrow" to "⇎",
            ),
        )
        // big operators, misc symbols
        putAll(
            mapOf(
                "sum" to "∑", "prod" to "∏", "coprod" to "∐", "int" to "∫", "iint" to "∬", "iiint" to "∭", "iiiint" to "⨌", "oint" to "∮",
                "oiint" to "∯", "oiiint" to "∰", "bigcup" to "⋃", "bigcap" to "⋂", "bigvee" to "⋁", "bigwedge" to "⋀", "bigoplus" to "⨁",
                "bigotimes" to "⨂", "bigodot" to "⨀", "biguplus" to "⨄", "bigsqcup" to "⨆",
                "infty" to "∞", "partial" to "∂", "nabla" to "∇", "forall" to "∀", "exists" to "∃", "nexists" to "∄", "neg" to "¬", "lnot" to "¬",
                "emptyset" to "∅", "varnothing" to "∅", "angle" to "∠", "measuredangle" to "∡", "sphericalangle" to "∢", "therefore" to "∴",
                "because" to "∵", "ell" to "ℓ", "hbar" to "ℏ", "hslash" to "ℏ", "Re" to "ℜ", "Im" to "ℑ", "wp" to "℘", "aleph" to "ℵ", "beth" to "ℶ",
                "gimel" to "ℷ", "prime" to "′", "backprime" to "‵", "degree" to "°", "top" to "⊤", "bot" to "⊥", "clubsuit" to "♣", "diamondsuit" to "♢",
                "heartsuit" to "♡", "spadesuit" to "♠", "flat" to "♭", "natural" to "♮", "sharp" to "♯", "square" to "□", "Box" to "□", "blacksquare" to "■",
                "checkmark" to "✓", "dag" to "†", "ddag" to "‡", "S" to "§", "P" to "¶", "copyright" to "©", "pounds" to "£", "euro" to "€",
                "complement" to "∁", "imath" to "ı", "jmath" to "ȷ", "mho" to "℧", "Finv" to "Ⅎ", "eth" to "ð", "surd" to "√", "lightning" to "↯",
                "ldots" to "…", "cdots" to "⋯", "dots" to "…", "dotsc" to "…", "dotsb" to "⋯", "dotsm" to "⋯", "dotsi" to "⋯", "vdots" to "⋮",
                "ddots" to "⋱", "iddots" to "⋰", "colon" to ":", "vert" to "|", "Vert" to "‖", "|" to "‖", "lvert" to "|", "rvert" to "|",
                "lVert" to "‖", "rVert" to "‖", "langle" to "⟨", "rangle" to "⟩", "lceil" to "⌈", "rceil" to "⌉", "lfloor" to "⌊", "rfloor" to "⌋",
                "lbrace" to "{", "rbrace" to "}", "lbrack" to "[", "rbrack" to "]", "backslash" to "\\", "llbracket" to "⟦", "rrbracket" to "⟧",
                "ulcorner" to "⌜", "urcorner" to "⌝", "llcorner" to "⌞", "lrcorner" to "⌟", "textbackslash" to "\\", "textasciitilde" to "~",
                "textdegree" to "°", "textmu" to "µ", "AA" to "Å", "aa" to "å", "O" to "Ø", "o" to "ø", "ss" to "ß", "ae" to "æ", "AE" to "Æ",
                "celsius" to "℃", "ohm" to "Ω", "micro" to "µ", "angstrom" to "Å", "perthousand" to "‰",
            ),
        )
        // spacing and sizing: nothing to draw
        for (k in listOf("left", "right", "middle", "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "Biggl", "Biggr",
            "displaystyle", "textstyle", "scriptstyle", "scriptscriptstyle", "limits", "nolimits", "nonumber", "notag", "label", "tag",
            "hline", "toprule", "midrule", "bottomrule", "centering", "noindent", "relax", "strut", "mathstrut", "allowbreak", "nobreak")) put(k, "")
        put("quad", "  "); put("qquad", "    "); put(",", " "); put(";", " "); put(":", " "); put(">", " "); put("!", ""); put(" ", " ")
        put("enspace", " "); put("thinspace", " "); put("medspace", " "); put("thickspace", " "); put("space", " "); put("nobreakspace", " ")
        // escaped characters
        for (c in listOf("{", "}", "%", "$", "&", "#", "_")) put(c, c)
    }

    /** Commands printed as upright operator names: \sin x → sin x. */
    private val OPERATORS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc", "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "coth", "sech", "csch", "arsinh", "arcosh", "artanh",
        "log", "ln", "lg", "exp", "lim", "liminf", "limsup", "sup", "inf", "max", "min", "arg", "argmax", "argmin", "det", "dim", "ker", "deg", "gcd", "lcm",
        "hom", "Pr", "tr", "Tr", "rank", "span", "diag", "sgn", "sign", "mod", "Var", "Cov", "E", "erf", "Res", "id", "im", "Ker", "codim", "vol",
    )

    private const val SUP_FROM = "0123456789+-=()abcdefghijklmnoprstuvwxyzABDEGHIJKLMNOPRTUVWβγδθιφχ′"
    private const val SUP_TO = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁⱽᵂᵝᵞᵟᶿᶥᵠᵡ′"
    private const val SUB_FROM = "0123456789+-=()aehijklmnoprstuvxβγρφχ"
    private const val SUB_TO = "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓᵦᵧᵨᵩᵪ"

    fun superscript(s: String): String? {
        val t = s.replace("−", "-").replace("∗", "*")
        if (t == "*") return "*"
        if (t == "′" || t == "′") return "′"
        if (t.isEmpty() || t.any { it !in SUP_FROM && it != ' ' }) return null
        return t.filter { it != ' ' }.map { SUP_TO[SUP_FROM.indexOf(it)] }.joinToString("")
    }

    fun subscript(s: String): String? {
        val t = s.replace("−", "-")
        if (t.isEmpty() || t.any { it !in SUB_FROM && it != ' ' }) return null
        return t.filter { it != ' ' }.map { SUB_TO[SUB_FROM.indexOf(it)] }.joinToString("")
    }

    private fun styled(text: String, upper: Int, lower: Int, digits: Int, exceptions: Map<Char, String>): String = buildString {
        for (c in text) {
            val ex = exceptions[c]
            when {
                ex != null -> append(ex)
                c in 'A'..'Z' && upper > 0 -> appendCodePoint(upper + (c - 'A'))
                c in 'a'..'z' && lower > 0 -> appendCodePoint(lower + (c - 'a'))
                c in '0'..'9' && digits > 0 -> appendCodePoint(digits + (c - '0'))
                else -> append(c)
            }
        }
    }

    private fun mathbb(t: String) = styled(t, 0x1D538, 0x1D552, 0x1D7D8, mapOf('C' to "ℂ", 'H' to "ℍ", 'N' to "ℕ", 'P' to "ℙ", 'Q' to "ℚ", 'R' to "ℝ", 'Z' to "ℤ"))
    private fun mathcal(t: String) = styled(t, 0x1D49C, 0x1D4B6, 0, mapOf('B' to "ℬ", 'E' to "ℰ", 'F' to "ℱ", 'H' to "ℋ", 'I' to "ℐ", 'L' to "ℒ", 'M' to "ℳ", 'R' to "ℛ", 'e' to "ℯ", 'g' to "ℊ", 'o' to "ℴ"))
    private fun mathfrak(t: String) = styled(t, 0x1D504, 0x1D51E, 0, mapOf('C' to "ℭ", 'H' to "ℌ", 'I' to "ℑ", 'R' to "ℜ", 'Z' to "ℨ"))
    private fun mathbf(t: String) = styled(t, 0x1D400, 0x1D41A, 0x1D7CE, emptyMap())
    private fun mathsf(t: String) = styled(t, 0x1D5A0, 0x1D5BA, 0x1D7E2, emptyMap())
    private fun mathtt(t: String) = styled(t, 0x1D670, 0x1D68A, 0x1D7F6, emptyMap())

    /** A combining mark on each character (a bar over "AB" covers both). */
    private fun accent(t: String, mark: Char): String =
        if (t.isEmpty()) mark.toString() else buildString { for (ch in t) { append(ch); if (!ch.isWhitespace()) append(mark) } }

    /** Wraps in parentheses when the piece would otherwise be misread next to "/" or a script. */
    private const val INFIX = "+-−=±∓·×/<>≤≥≠≈∣,:;∈→⇒∪∩⊂⊆∧∨"

    /** No operator and no space outside brackets: the piece reads as one term. */
    private fun oneTerm(s: String): Boolean {
        var depth = 0
        for (c in s) {
            when (c) {
                '(', '[' -> depth++
                ')', ']' -> depth--
                else -> if (depth == 0 && (c == ' ' || c in INFIX)) return false
            }
        }
        return true
    }

    /**
     * Wraps in parentheses when the piece would otherwise be misread next to "/" or a script. Spaces between
     * single symbols go ("∂ t" → "∂t"), but an operator word keeps its space ("sin x").
     */
    private fun group(t: String, denominator: Boolean = false): String {
        val s = t.trim()
        if (s.codePointCount(0, s.length) <= 1) return s
        if (s.startsWith("(") && s.endsWith(")") && balancedOuter(s)) return s
        val compact = if (Regex("[A-Za-z]{2,}").containsMatchIn(s)) s else s.replace(" ", "")
        if (!oneTerm(compact)) return "($s)"
        // Below a fraction bar a product with brackets in it ("k!(n−k)!") needs its own; one call ("P(B)") does not.
        if (denominator && compact.contains('(') && !Regex("^[\\p{L}][\\p{L}\\p{N}]*\\([^()]*\\)$").matches(compact)) return "($compact)"
        return compact
    }

    private fun balancedOuter(s: String): Boolean {
        var depth = 0
        for ((i, c) in s.withIndex()) {
            if (c == '(') depth++ else if (c == ')') depth--
            if (depth == 0 && i < s.length - 1) return false
        }
        return depth == 0
    }

    // ------------------------------------------------------------------ parser

    private class Parser(val s: String) {
        var i = 0

        fun peek(): Char? = if (i < s.length) s[i] else null

        fun skipSpaces() { while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) i++ }

        fun readCommand(): String {
            // after a backslash
            if (i >= s.length) return ""
            if (!s[i].isLetter()) return s[i++].toString()
            val start = i
            while (i < s.length && s[i].isLetter()) i++
            if (i < s.length && s[i] == '*') i++ // starred forms
            return s.substring(start, i).removeSuffix("*")
        }

        /** One argument: a {group}, a command, or a single character. */
        fun argument(): String {
            skipSpaces()
            val c = peek() ?: return ""
            return when (c) {
                '{' -> { i++; parseUntil('}') }
                '\\' -> { i++; command(readCommand()) }
                else -> { i++; c.toString() }
            }
        }

        /** Raw text of a {group}, unparsed (for \text, \ce, environment names). */
        fun rawGroup(): String {
            skipSpaces()
            if (peek() != '{') return argument()
            i++
            val start = i
            var depth = 1
            while (i < s.length) {
                when (s[i]) {
                    '\\' -> i++
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) break }
                }
                i++
            }
            val r = s.substring(start, i.coerceAtMost(s.length))
            if (i < s.length) i++
            return r
        }

        fun optional(): String? {
            skipSpaces()
            if (peek() != '[') return null
            i++
            val start = i
            var depth = 1
            while (i < s.length) {
                if (s[i] == '[') depth++ else if (s[i] == ']') { depth--; if (depth == 0) break }
                i++
            }
            val r = s.substring(start, i.coerceAtMost(s.length))
            if (i < s.length) i++
            return toUnicode(r)
        }

        fun parseUntil(close: Char?): String {
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                if (close != null && c == close) { i++; return out.toString() }
                when (c) {
                    '\\' -> {
                        i++
                        if (peek() == '\\') { i++; optional(); out.append('\n') } // line break (with optional spacing)
                        else out.append(command(readCommand()))
                    }
                    '{' -> { i++; out.append(parseUntil('}')) }
                    '^', '_' -> {
                        i++
                        val body = argument()
                        out.append(script(body, c == '^'))
                    }
                    '&' -> { i++; out.append("  ") }
                    '~' -> { i++; out.append(' ') }
                    '\'' -> { i++; out.append('′') }
                    '-' -> { i++; out.append(if (peek() == '-' && close == null) "−" else "−") }
                    '*' -> { i++; out.append('∗') }
                    else -> { i++; out.append(c) }
                }
            }
            return out.toString()
        }

        /** A relation or binary operator command comes next (\\cdot, \\leq…): no need to bracket before it. */
        fun isOperatorAhead(k: Int): Boolean {
            val m = Regex("^\\\\([A-Za-z]+)").find(s.substring(k)) ?: return false
            val sym = SYMBOLS[m.groupValues[1]] ?: return false
            return sym.isEmpty() || sym.all { it in INFIX || it in "≡≅≃∼∝⟹⟺⇔→←↔⇌·∘×÷±∓" } || m.groupValues[1] in setOf("quad", "qquad")
        }

        fun script(body: String, up: Boolean): String {
            val b = body.trim()
            val direct = if (up) superscript(b) else subscript(b)
            if (direct != null) return direct
            val mark = if (up) "^" else "_"
            // One symbol needs no brackets; anything longer gets them, so "e^(iπ)" cannot be misread as "e^i·π".
            // Plain words in subscripts ("I_enc", "d_model") read naturally without.
            val word = b.length in 2..8 && b.all { it.isLetter() } && !up
            return if (b.codePointCount(0, b.length) == 1 || word) "$mark$b" else "$mark($b)"
        }

        fun command(name: String): String {
            SYMBOLS[name]?.let { return it }
            if (name in OPERATORS) return " $name "
            return when (name) {
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    val a = argument(); val b = argument()
                    val f = "${group(a)}/${group(b, denominator = true)}"
                    // Something written right after the fraction ("½ R", "∂/∂t Ψ") must not read as part of its bottom.
                    var k = i
                    while (k < s.length && s[k] == ' ') k++
                    val next = if (k < s.length) s[k] else ' '
                    if (next.isLetterOrDigit() || next == '\\' && !s.startsWith("\\right", k) && !s.startsWith("\\\\", k) && !isOperatorAhead(k) || next == '(') "($f)" else f
                }
                "binom", "dbinom", "tbinom", "choose" -> {
                    val n = argument(); val k = argument()
                    "C(${n.trim()}, ${k.trim()})"
                }
                "sqrt" -> {
                    val idx = optional()?.trim()
                    val body = argument()
                    val root = when (idx) { null, "", "2" -> "√"; "3" -> "∛"; "4" -> "∜"; else -> (superscript(idx) ?: "^($idx)") + "√" }
                    root + group(body)
                }
                "text", "textrm", "textnormal", "mathrm", "textup", "operatorname", "mbox", "hbox", "textit", "textsl", "mathit", "emph", "textsf", "texttt" -> {
                    val raw = rawGroup()
                    if (name == "operatorname") " ${toUnicode(raw)} " else textBody(raw)
                }
                "textbf", "mathbf", "boldsymbol", "bm", "pmb" -> mathbf(argument())
                "mathbb", "Bbb", "mathds" -> mathbb(argument())
                "mathcal", "mathscr", "cal" -> mathcal(argument())
                "mathfrak", "frak" -> mathfrak(argument())
                "mathsf" -> mathsf(argument())
                "mathtt" -> mathtt(argument())
                "vec", "overrightarrow" -> accent(argument(), '⃗')
                "overleftarrow" -> accent(argument(), '⃖')
                "hat", "widehat" -> accent(argument(), '̂')
                "tilde", "widetilde" -> accent(argument(), '̃')
                "bar", "overline" -> accent(argument(), '̅')
                "underline" -> accent(argument(), '̲')
                "dot" -> accent(argument(), '̇')
                "ddot" -> accent(argument(), '̈')
                "dddot" -> accent(argument(), '⃛')
                "acute" -> accent(argument(), '́')
                "grave" -> accent(argument(), '̀')
                "check" -> accent(argument(), '̌')
                "breve" -> accent(argument(), '̆')
                "mathring" -> accent(argument(), '̊')
                "cancel", "bcancel", "xcancel", "sout" -> accent(argument(), '̶')
                "not" -> argument().let { if (it.length == 1) "$it̸" else "¬$it" }
                "overbrace", "underbrace" -> argument()
                "boxed", "fbox", "phantom", "hphantom", "vphantom", "smash", "mathclap", "mathllap", "mathrlap", "llap", "rlap", "displaylimits" -> {
                    val a = argument(); if (name.contains("phantom")) "" else a
                }
                "color", "textcolor" -> { if (name == "textcolor") { rawGroup(); argument() } else { rawGroup(); "" } }
                "colorbox" -> { rawGroup(); argument() }
                "hspace", "vspace", "kern", "mkern", "mskip", "hskip", "rule", "raisebox" -> { rawGroup(); if (name == "rule") rawGroup(); "" }
                "overset", "stackrel" -> { val top = argument(); val base = argument(); "$base${superscript(top.trim()) ?: "^(${top.trim()})"}" }
                "underset" -> { val bot = argument(); val base = argument(); "$base${subscript(bot.trim()) ?: "_(${bot.trim()})"}" }
                "xrightarrow", "xleftarrow", "xRightarrow", "xLeftarrow", "xleftrightarrow" -> {
                    val under = optional(); val over = argument().trim()
                    val arrow = when (name) { "xleftarrow" -> "←"; "xRightarrow" -> "⇒"; "xLeftarrow" -> "⇐"; "xleftrightarrow" -> "↔"; else -> "→" }
                    " " + (if (over.isNotEmpty()) "─$over─" else "") + arrow + (under?.let { "($it)" } ?: "") + " "
                }
                "pmod" -> " (mod ${argument().trim()})"
                "bmod" -> " mod "
                "mod" -> " mod "
                "ce", "pu" -> " ${chem(rawGroup())} "
                "begin" -> environment(rawGroup().trim())
                "end" -> { rawGroup(); "" }
                "substack" -> argument().replace("\n", ", ")
                "sideset" -> { argument(); argument(); "" }
                "operatornamewithlimits" -> " ${argument()} "
                "newcommand", "renewcommand", "def", "DeclareMathOperator" -> { rawGroup(); optional(); rawGroup(); "" }
                "" -> ""
                else -> name // an unknown command: its name reads better than a backslash
            }
        }

        /** \text{…}: literal text, but $…$ inside it is maths again. */
        fun textBody(raw: String): String {
            if (!raw.contains('$')) return raw.replace("\\%", "%").replace("\\&", "&").replace("\\_", "_").replace("\\{", "{").replace("\\}", "}")
            return raw.split('$').mapIndexed { k, part -> if (k % 2 == 1) toUnicode(part) else part }.joinToString("")
        }

        fun environment(name: String): String {
            val base = name.removeSuffix("*")
            // Body up to the matching \end{name}.
            val endTag = "\\end{$name}"
            var depth = 1
            var j = i
            val beginTag = "\\begin{$name}"
            var endAt = -1
            while (j < s.length) {
                if (s.startsWith(beginTag, j)) { depth++; j += beginTag.length; continue }
                if (s.startsWith(endTag, j)) { depth--; if (depth == 0) { endAt = j; break }; j += endTag.length; continue }
                j++
            }
            val body = if (endAt < 0) s.substring(i) else s.substring(i, endAt)
            i = if (endAt < 0) s.length else endAt + endTag.length
            if (base == "array" || base == "tabular") {
                // column spec
                val b = body.trimStart()
                val rest = if (b.startsWith("{")) Parser(b).let { p -> p.rawGroup(); b.substring(p.i) } else b
                return matrix(rest, "", "")
            }
            return when (base) {
                "pmatrix", "smallmatrix" -> matrix(body, "(", ")")
                "bmatrix" -> matrix(body, "[", "]")
                "Bmatrix" -> matrix(body, "{", "}")
                "vmatrix" -> matrix(body, "|", "|")
                "Vmatrix" -> matrix(body, "‖", "‖")
                "matrix" -> matrix(body, "", "")
                "cases", "dcases", "rcases" -> rows(body).joinToString("\n") { r ->
                    "{ " + r.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("  ") { it }.let { line ->
                        // "x², x ≥ 0": a comma between value and condition, never two
                        if (r.size >= 2 && !r[0].trim().endsWith(",")) line.replaceFirst("  ", ", ") else line
                    }
                }
                else -> rows(body).joinToString("\n") { r -> r.joinToString(" ") { it.trim() } } // align, gather, equation, split, multline…
            }
        }

        fun rows(body: String): List<List<String>> =
            splitTop(body, "\\\\").map { row -> splitTop(row, "&").map { toUnicode(it) } }.filter { r -> r.any { it.isNotBlank() } }

        /** A small matrix reads as rows separated by semicolons; a larger one keeps one row per line. */
        fun matrix(body: String, open: String, close: String): String {
            val r = rows(body)
            val cells = r.map { row -> row.joinToString("  ") { it.trim() } }
            return if (r.size <= 3 && cells.sumOf { it.length } <= 28) "$open${cells.joinToString("; ")}$close"
            else cells.joinToString("\n") { "$open $it $close".trim() }
        }

        /** Splits at a separator that is not inside braces or a nested environment. */
        fun splitTop(text: String, sep: String): List<String> {
            val parts = ArrayList<String>()
            var depth = 0
            var env = 0
            var start = 0
            var k = 0
            while (k < text.length) {
                when {
                    text.startsWith("\\begin{", k) -> { env++; k += 7; continue }
                    text.startsWith("\\end{", k) -> { env--; k += 5; continue }
                    text[k] == '\\' && sep != "\\\\" -> { k += 2; continue }
                    text[k] == '{' -> depth++
                    text[k] == '}' -> depth--
                    depth == 0 && env == 0 && text.startsWith(sep, k) -> {
                        parts.add(text.substring(start, k)); k += sep.length; start = k
                        if (sep == "\\\\") { val p = Parser(text); p.i = k; if (p.optional() != null) { k = p.i; start = k } }
                        continue
                    }
                    text[k] == '\\' -> { k += 2; continue }
                }
                k++
            }
            parts.add(text.substring(start))
            return parts
        }
    }

    /** mhchem: \ce{2H2 + O2 -> 2H2O}, \ce{SO4^2-}, \ce{CO2 ^}, \ce{Fe^{3+}}. */
    fun chem(src: String): String {
        val s = src.trim()
        val out = StringBuilder()
        var i = 0
        fun arrow(): String? {
            val arrows = listOf("<=>>" to "⇌", "<<=>" to "⇌", "<=>" to "⇌", "<->" to "↔", "<-->" to "⇄", "->" to "→", "<-" to "←", "=" to "=")
            for ((a, u) in arrows) if (s.startsWith(a, i)) { i += a.length; return u }
            return null
        }
        var lastWasElement = false
        while (i < s.length) {
            val c = s[i]
            val a = if (c == '<' || c == '-' && s.startsWith("->", i)) arrow() else null
            if (a != null) {
                // optional [conditions] over the arrow
                var cond = ""
                if (i < s.length && s[i] == '[') { val e = s.indexOf(']', i); if (e > 0) { cond = s.substring(i + 1, e); i = e + 1 } }
                out.append(" $a").append(if (cond.isNotEmpty()) "(${toUnicode(cond)}) " else " ")
                lastWasElement = false
                continue
            }
            when {
                c == '^' -> {
                    i++
                    val body = if (i < s.length && s[i] == '{') { val e = s.indexOf('}', i); val b = s.substring(i + 1, if (e < 0) s.length else e); i = if (e < 0) s.length else e + 1; b }
                    else { val st = i; while (i < s.length && (s[i].isDigit() || s[i] == '+' || s[i] == '-')) i++; s.substring(st, i) }
                    if (body.isEmpty()) out.append(" ↑") else out.append(superscript(body) ?: "^($body)")
                    lastWasElement = false
                }
                c == '_' -> {
                    i++
                    val body = if (i < s.length && s[i] == '{') { val e = s.indexOf('}', i); val b = s.substring(i + 1, if (e < 0) s.length else e); i = if (e < 0) s.length else e + 1; b }
                    else { val st = i; while (i < s.length && s[i].isDigit()) i++; s.substring(st, i) }
                    out.append(subscript(body) ?: "_($body)")
                }
                c == 'v' && (i + 1 >= s.length || s[i + 1] == ' ') && (i == 0 || s[i - 1] == ' ') -> { out.append("↓"); i++ }
                c.isDigit() && lastWasElement -> {
                    val st = i
                    while (i < s.length && s[i].isDigit()) i++
                    out.append(subscript(s.substring(st, i)))
                }
                c.isUpperCase() -> {
                    out.append(c); i++
                    while (i < s.length && s[i].isLowerCase()) { out.append(s[i]); i++ }
                    lastWasElement = true
                }
                c == ')' || c == ']' -> { out.append(c); i++; lastWasElement = true }
                (c == '+' || c == '-') && lastWasElement && (i + 1 >= s.length || s[i + 1] == ' ' || s[i + 1] == ']' || s[i + 1] == '}') -> {
                    out.append(if (c == '+') "⁺" else "⁻"); i++ // H+ → H⁺, OH- → OH⁻ (a lone + between species stays)
                }
                c == '\\' -> {
                    val p = Parser(s); p.i = i + 1
                    out.append(p.command(p.readCommand())); i = p.i; lastWasElement = false
                }
                c == '$' -> {
                    val e = s.indexOf('$', i + 1)
                    if (e > 0) { out.append(toUnicode(s.substring(i + 1, e))); i = e + 1 } else { out.append(c); i++ }
                }
                c == '{' || c == '}' -> i++
                else -> { out.append(c); i++; lastWasElement = c == ')' }
            }
        }
        return out.toString().replace(Regex(" +"), " ").trim()
    }
}

/** Kept for existing callers. */
fun texToUnicode(src: String): String = TexMath.toUnicode(src)

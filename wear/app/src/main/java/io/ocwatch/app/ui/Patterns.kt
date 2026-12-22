package io.ocwatch.app.ui

import io.ocwatch.app.Spare

private val made = HashMap<String, Regex>().also { m -> Spare.add { synchronized(m) { m.clear() } } }

/** The pattern [p], made once: making one takes longer than most of what is done with it, and lists ask for the same few again and again. */
internal fun re(p: String): Regex = synchronized(made) { made.getOrPut(p) { Regex(p) } }

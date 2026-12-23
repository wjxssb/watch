package io.ocwatch.app.data

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.ConnectivityManager
import io.ocwatch.app.net.Link
import io.ocwatch.app.net.Prefs
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/** The app's link to a PC of a test's own, on [port] of this computer, without an Android under it. */
internal fun linkTo(port: Int): Link {
    val held = ConcurrentHashMap<String, Any>(mapOf("mode" to "direct", "targetHost" to "127.0.0.1", "targetPort" to port, "deviceId" to "d", "secret" to "s"))
    val edit: SharedPreferences.Editor = fake { self, name, a ->
        if (name.startsWith("put")) a[1]?.let { held[a[0] as String] = it }
        when (name) { "commit" -> true; "apply" -> null; else -> self }
    }
    val prefs: SharedPreferences = fake { _, name, a -> if (name == "edit") edit else held[a[0]] ?: a[1] }
    val context = object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int) = prefs
        override fun getSystemService(name: String): Any = Class.forName("sun.misc.Unsafe").let { u ->
            val f = u.getDeclaredField("theUnsafe").apply { isAccessible = true }
            u.getMethod("allocateInstance", Class::class.java).invoke(f.get(null), ConnectivityManager::class.java)
        }
    }
    return Link(context, Prefs(context))
}

private inline fun <reified T> fake(crossinline does: (Any, String, Array<out Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader ?: ConcurrentHashMap::class.java.classLoader, arrayOf(T::class.java)) { self, m, a -> does(self, m.name, a ?: emptyArray()) } as T

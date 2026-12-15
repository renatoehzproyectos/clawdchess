package com.clawd.chessbuddy

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Acceso a Shizuku: ejecutar comandos con permisos de shell (adb). */
object ShizukuHelper {
    fun available(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun granted(): Boolean = try {
        available() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    /** Shizuku.newProcess es privado en la API 13; se llama por reflexión (patrón habitual). */
    fun newProcess(vararg cmd: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        m.isAccessible = true
        return m.invoke(null, arrayOf(*cmd), null, null) as Process
    }

    /** Ejecuta un comando de shell y devuelve su salida (stdout + stderr). */
    fun exec(command: String): String {
        val p = newProcess("sh", "-c", command)
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        p.waitFor()
        return out + err
    }

    /** Concede por shell los permisos que normalmente se dan a mano. */
    fun grantPermissions(pkg: String): String {
        val a = exec("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        val b = exec("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        return (a + b).trim()
    }
}

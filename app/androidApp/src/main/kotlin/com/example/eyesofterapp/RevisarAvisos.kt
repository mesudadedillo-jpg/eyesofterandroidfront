package com.example.eyesofterapp

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.eyesofterapp.data.network.EyesApi
import com.example.eyesofterapp.data.network.HttpClientFactory
import com.example.eyesofterapp.data.network.ResultadoRed
import com.example.eyesofterapp.data.session.SesionGuardada
import com.google.firebase.FirebaseApp
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Avisos con la app CERRADA aunque no haya push de Firebase (sin google-services.json en el APK o
 * sin FIREBASE_SERVICE_ACCOUNT en el servidor). Android la ejecuta cada ~15 minutos (el mínimo que
 * permite) con internet: revisa la bandeja y muestra en la barra de notificaciones lo que llegó
 * después de la última vez que se abrió la app. Si Firebase funciona de los dos lados, no hace nada:
 * la push llega al instante.
 */
class RevisarAvisos(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (AppVisible.ahora) return Result.success() // con la app abierta la bandeja se revisa cada 5 s
        val sesion = SesionGuardada().leer() ?: return Result.success()
        if (sesion.user.perfilAlumno) return Result.success() // los avisos son del tutor
        val client = HttpClientFactory.create()
        try {
            if (FirebaseApp.getApps(applicationContext).isNotEmpty() && pushEnServidor(client)) return Result.success()
            val api = EyesApi(client, token = { sesion.token }, alVencerSesion = {})
            val bandeja = (api.bandeja() as? ResultadoRed.Exito)?.data ?: return Result.success()
            val mostrados = AvisosMostrados(applicationContext)
            val desde = mostrados.vistoHasta()
            val nuevos = bandeja.notificaciones.filter { n ->
                !n.leida && n.id !in mostrados.ids() &&
                    (desde == null || runCatching { Instant.parse(n.creadaEn) > desde }.getOrDefault(false))
            }
            // Pocos y los más recientes: si se acumularon muchos, la app los muestra todos al abrirla.
            nuevos.take(4).forEach { mostrarAviso(applicationContext, it.id, it.titulo, it.mensaje, it.datos["ruta"]) }
            if (nuevos.size > 4) {
                mostrarAviso(applicationContext, "resumen", "EYESOFTER", "Tienes ${bandeja.noLeidas} avisos sin leer.", null)
            }
            mostrados.marcar(nuevos.map { it.id })
            return Result.success()
        } finally {
            client.close()
        }
    }

    /** /salud dice si el servidor manda push de Firebase. */
    private suspend fun pushEnServidor(client: HttpClient): Boolean = runCatching {
        client.get("/salud").body<JsonObject>()["push"]?.jsonPrimitive?.booleanOrNull == true
    }.getOrDefault(false)

    companion object {
        private const val NOMBRE = "revisar_avisos"

        /** Se programa al abrir la app; KEEP no reinicia la cuenta si ya estaba. */
        fun programar(context: Context) {
            val pedido = PeriodicWorkRequestBuilder<RevisarAvisos>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NOMBRE, ExistingPeriodicWorkPolicy.KEEP, pedido)
        }
    }
}

/** Si la app está en pantalla (la actualiza MainActivity). */
object AppVisible {
    @Volatile var ahora: Boolean = false
}

/** Qué avisos ya se mostraron y hasta cuándo se vieron con la app abierta (para no repetir). */
class AvisosMostrados(context: Context) {
    private val prefs = context.getSharedPreferences("avisos_mostrados", Context.MODE_PRIVATE)

    fun ids(): Set<String> = prefs.getStringSet(IDS, emptySet()).orEmpty()

    fun marcar(nuevos: List<String>) {
        if (nuevos.isEmpty()) return
        // Solo los últimos 200: es para no repetir, no un historial.
        val todos = (ids().toList() + nuevos).distinct().takeLast(200).toSet()
        prefs.edit().putStringSet(IDS, todos).apply()
    }

    fun vistoHasta(): Instant? = prefs.getLong(VISTO_HASTA, 0L).takeIf { it > 0 }?.let { Instant.fromEpochMilliseconds(it) }

    /** Lo que llegó antes de este momento ya se vio en la app (campana y lista de avisos). */
    fun appVistaAhora() = prefs.edit().putLong(VISTO_HASTA, Clock.System.now().toEpochMilliseconds()).apply()

    private companion object {
        const val IDS = "ids"
        const val VISTO_HASTA = "visto_hasta"
    }
}

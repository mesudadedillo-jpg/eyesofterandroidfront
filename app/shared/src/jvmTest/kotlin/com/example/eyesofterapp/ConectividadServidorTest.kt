package com.example.eyesofterapp

import com.example.eyesofterapp.data.model.LoginRequestDto
import com.example.eyesofterapp.data.network.AuthApi
import com.example.eyesofterapp.data.network.EyesApi
import com.example.eyesofterapp.data.network.HttpClientFactory
import com.example.eyesofterapp.data.network.OpticasApi
import com.example.eyesofterapp.data.network.ResultadoRed
import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.url
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Pruebas de CONECTIVIDAD app → servidor de EYESOFTER Suite (eyesofterandroid).
 *
 * Usan el cliente HTTP REAL de la app (HttpClientFactory, AuthApi, EyesApi, OpticasApi) apuntando a
 * EYESOFTER_API_URL. Sin esa variable se omiten, para que el build no dependa de la red.
 *
 *  - Solo EYESOFTER_API_URL (p. ej. producción): pruebas públicas que no cambian datos.
 *  - Además EYESOFTER_CUENTAS_PRUEBA=1: servidor local sembrado con las cuentas de prueba
 *    (tutor@eyesofter.mx / Eyesofter123!). NUNCA contra producción.
 *  - Además EYESOFTER_FOLIO: el tutor debe ver el tamizaje con ese folio que mandó el escritorio
 *    (cadena completa escritorio → servidor → app).
 */
class ConectividadServidorTest {

    private val url: String? = System.getenv("EYESOFTER_API_URL")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    private val cuentas = System.getenv("EYESOFTER_CUENTAS_PRUEBA") == "1"
    private val folio: String? = System.getenv("EYESOFTER_FOLIO")?.takeIf { it.isNotBlank() }

    /** El mismo cliente de la app (JSON, timeouts, logs), pero apuntando al servidor de la prueba. */
    private val cliente: HttpClient? = url?.let { u -> HttpClientFactory.create().config { defaultRequest { url(u) } } }

    @AfterTest
    fun cerrar() { cliente?.close() }

    private fun omitir(motivo: String) = println("[Conectividad] OMITIDA: $motivo")

    private suspend fun login(usuario: String, password: String = "Eyesofter123!") =
        AuthApi(cliente!!).login(LoginRequestDto(usuario, password), timeoutMs = 15_000)

    private suspend fun tokenDe(usuario: String): String =
        when (val r = login(usuario)) {
            is ResultadoRed.Exito -> r.data.token
            else -> fail("login de $usuario falló: $r")
        }

    // ---------- Públicas (seguras contra producción) ----------

    @Test
    fun a01_saludDelServidor(): Unit = runBlocking {
        if (cliente == null) return@runBlocking omitir("EYESOFTER_API_URL no definida")
        val r = OpticasApi(cliente).verificarSalud()
        assertEquals(ResultadoRed.Exito(true), r, "GET /salud desde la app")
    }

    @Test
    fun a02_rutaProtegidaRechazaSinSesionYConTokenVencido(): Unit = runBlocking {
        if (cliente == null) return@runBlocking omitir("EYESOFTER_API_URL no definida")
        // Sin token: 401, y no hay sesión que cerrar.
        var cerrada = false
        val sinToken = EyesApi(cliente, token = { null }, alVencerSesion = { cerrada = true }).bandeja()
        assertIs<ResultadoRed.ErrorCliente>(sinToken, "sin token debe responder 401: $sinToken")
        assertEquals(401, sinToken.codigo)
        assertTrue(!cerrada, "sin token no hay sesión que cerrar")
        // Token inventado o vencido: 401 y la app cierra la sesión guardada.
        var vencida = false
        val conFalso = EyesApi(cliente, token = { "token.inventado.vencido" }, alVencerSesion = { vencida = true }).bandeja()
        assertIs<ResultadoRed.ErrorCliente>(conFalso, "token falso debe responder 401: $conFalso")
        assertEquals(401, conFalso.codigo)
        assertTrue(vencida, "la app debe cerrar la sesión ante un 401 con token")
    }

    @Test
    fun a03_servidorDevuelveJsonParaLaApp(): Unit = runBlocking {
        if (cliente == null) return@runBlocking omitir("EYESOFTER_API_URL no definida")
        val r = cliente.get("/salud")
        assertTrue(r.headers["Content-Type"]?.contains("json") == true, "Content-Type de /salud: ${r.headers["Content-Type"]}")
    }

    // ---------- Con cuentas de prueba (solo servidor local) ----------

    @Test
    fun a10_loginDelTutorConLaCuentaDelPortal(): Unit = runBlocking {
        if (cliente == null || !cuentas) return@runBlocking omitir("requiere EYESOFTER_API_URL y EYESOFTER_CUENTAS_PRUEBA=1")
        val r = login("tutor@eyesofter.mx")
        assertIs<ResultadoRed.Exito<*>>(r, "login: $r")
    }

    @Test
    fun a11_contrasenaIncorrecta(): Unit = runBlocking {
        if (cliente == null || !cuentas) return@runBlocking omitir("requiere EYESOFTER_API_URL y EYESOFTER_CUENTAS_PRUEBA=1")
        val r = login("tutor2@eyesofter.mx", "incorrecta")
        assertIs<ResultadoRed.ErrorCliente>(r)
        assertEquals(401, r.codigo)
    }

    @Test
    fun a12_bandejaYTamizajesDelTutor(): Unit = runBlocking {
        if (cliente == null || !cuentas) return@runBlocking omitir("requiere EYESOFTER_API_URL y EYESOFTER_CUENTAS_PRUEBA=1")
        val token = tokenDe("tutor@eyesofter.mx")
        val api = EyesApi(cliente, token = { token }, alVencerSesion = { fail("no debe vencer la sesión") })
        assertIs<ResultadoRed.Exito<*>>(api.bandeja(), "GET /api/notificaciones")
        assertIs<ResultadoRed.Exito<*>>(api.consentimiento(), "GET /api/consentimiento")
        val t = api.tamizajes()
        assertIs<ResultadoRed.Exito<*>>(t, "GET /api/tamizajes: $t")
        assertIs<ResultadoRed.Exito<*>>(api.clinicas(), "GET /api/clinicas")
    }

    @Test
    fun a13_elTutorVeElTamizajeQueMandoElEscritorio(): Unit = runBlocking {
        if (cliente == null || !cuentas || folio == null) return@runBlocking omitir("requiere EYESOFTER_FOLIO (envío previo del escritorio)")
        val token = tokenDe("tutor@eyesofter.mx")
        val api = EyesApi(cliente, token = { token }, alVencerSesion = {})
        val lista = (api.tamizajes() as ResultadoRed.Exito).data
        val t = lista.firstOrNull { it.folio == folio } ?: fail("el tutor no ve el folio $folio: ${lista.map { it.folio }}")
        assertEquals("AMARILLO", t.semaforo)
        val detalle = api.tamizaje(t.id)
        assertIs<ResultadoRed.Exito<*>>(detalle, "GET /api/tamizajes/{id}")
        val bandeja = (api.bandeja() as ResultadoRed.Exito).data
        assertTrue(bandeja.notificaciones.any { it.tipo == "RESULTADO_TAMIZAJE" }, "debe llegar el aviso del resultado: ${bandeja.notificaciones.map { it.tipo }}")
    }

    @Test
    fun a14_otroTutorNoVeElTamizaje(): Unit = runBlocking {
        if (cliente == null || !cuentas || folio == null) return@runBlocking omitir("requiere EYESOFTER_FOLIO")
        val token = tokenDe("tutor2@eyesofter.mx")
        val lista = (EyesApi(cliente, token = { token }, alVencerSesion = {}).tamizajes() as ResultadoRed.Exito).data
        assertTrue(lista.none { it.folio == folio }, "un tutor ajeno no debe ver el tamizaje de otro alumno")
    }

    @Test
    fun a15_enfermeriaVeElSeguimiento(): Unit = runBlocking {
        if (cliente == null || !cuentas) return@runBlocking omitir("requiere EYESOFTER_API_URL y EYESOFTER_CUENTAS_PRUEBA=1")
        val token = tokenDe("enfermeria@eyesofter.mx")
        val r = EyesApi(cliente, token = { token }, alVencerSesion = {}).seguimiento()
        assertIs<ResultadoRed.Exito<*>>(r, "GET seguimiento con Enfermería: $r")
    }
}

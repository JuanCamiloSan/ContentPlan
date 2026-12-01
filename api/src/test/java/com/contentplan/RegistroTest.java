package com.contentplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * C12a (ADR 0007): lo que la base impone sobre el registro. Nadie se guarda sin aceptar los dos
 * documentos vigentes, y las aceptaciones no se pueden inventar, cambiar ni borrar desde la aplicación.
 * Se llama a las funciones con el rol de aplicación, como lo harán C14 y C9. Usa una base propia porque
 * algunas pruebas publican versiones nuevas de los documentos.
 */
class RegistroTest {

	private static final String IP = "203.0.113.7";

	private static PostgreSQLContainer base;

	@BeforeAll
	static void arrancarBaseYMigrarComoDueno() {
		base = RolesDePrueba.nuevaBase();
		base.start();
		Flyway.configure()
				.dataSource(base.getJdbcUrl(), RolesDePrueba.DUENO, RolesDePrueba.CLAVE_DUENO)
				.locations("classpath:db/migration")
				.load()
				.migrate();
	}

	@AfterAll
	static void detenerBase() {
		base.stop();
	}

	@AfterEach
	void retirarVersionesDePrueba() throws SQLException {
		comoDueno("DELETE FROM legal_document WHERE version > 1");
	}

	// ---- resolver_usuario: solo busca

	@Test
	void resolverUsuarioNoCreaANadie() throws SQLException {
		String sub = nuevoSub();

		assertThat(resolver(sub)).isNull();
		assertThat(personas(sub)).isZero();
	}

	@Test
	void resolverUsuarioDevuelveElUuidDeQuienEstaRegistrado() throws SQLException {
		String sub = nuevoSub();
		UUID persona = registrar(sub);

		assertThat(resolver(sub)).isEqualTo(persona);
	}

	@Test
	void resolverUsuarioRechazaUnSubVacio() {
		for (String sub : new String[] { null, "", "  " }) {
			assertThatThrownBy(() -> resolver(sub)).hasMessageContaining("Identidad incompleta");
		}
	}

	@Test
	void yaNoExisteLaVersionQueCreabaPersonas() throws SQLException {
		assertThat(texto("SELECT count(*) FROM pg_proc WHERE proname = 'resolver_usuario'")).isEqualTo("1");
		assertThat(texto("SELECT pg_get_function_identity_arguments(oid) FROM pg_proc "
				+ "WHERE proname = 'resolver_usuario'")).isEqualTo("p_google_sub text");
	}

	// ---- registrar_persona

	@Test
	void registrarCreaALaPersonaConSusDosAceptaciones() throws SQLException {
		String sub = nuevoSub();

		UUID persona = registrar(sub, "  Nueva@Example.COM ", vigente("terminos"), vigente("privacidad"), IP);

		// Correo normalizado y privilegios por defecto: nunca los decide quien llama
		assertThat(texto("SELECT email || '|' || max_workspaces || '|' || is_platform_admin FROM app_user "
				+ "WHERE id = '" + persona + "'")).isEqualTo("nueva@example.com|1|false");
		assertThat(texto("SELECT string_agg(d.kind || ':' || d.version || ':' || host(a.ip), ',' ORDER BY d.kind) "
				+ "FROM legal_acceptance a JOIN legal_document d ON d.id = a.document_id WHERE a.user_id = '"
				+ persona + "'")).isEqualTo("privacidad:1:" + IP + ",terminos:1:" + IP);
	}

	@Test
	void sinLasDosAceptacionesNoHayRegistro() throws SQLException {
		UUID terminos = vigente("terminos");
		UUID privacidad = vigente("privacidad");
		UUID[][] invalidas = { { null, privacidad }, { terminos, null }, { null, null }, { terminos, terminos },
				{ privacidad, terminos }, { UUID.randomUUID(), privacidad } };

		for (UUID[] par : invalidas) {
			String sub = nuevoSub();
			assertThatThrownBy(() -> registrar(sub, "a@example.com", par[0], par[1], IP))
					.hasMessageContaining("Se deben aceptar");
			assertThat(personas(sub)).isZero();
		}
	}

	@Test
	void unaIdentidadIncompletaOSinIpNoSeRegistra() throws SQLException {
		UUID t = vigente("terminos");
		UUID p = vigente("privacidad");
		String[][] invalidas = { { "", "a@example.com", IP }, { null, "a@example.com", IP },
				{ "sub-x", " ", IP }, { "sub-x", null, IP }, { "sub-x", "a@example.com", null } };

		for (String[] i : invalidas) {
			assertThatThrownBy(() -> registrar(i[0], i[1], t, p, i[2])).hasMessageContaining("Identidad incompleta");
		}
		assertThat(personas("sub-x")).isZero();
	}

	@Test
	void aceptarUnaVersionQueYaNoRigeSeRechaza() throws SQLException {
		UUID anterior = vigente("terminos");
		publicar("terminos", 2, "now()");
		String sub = nuevoSub();

		assertThatThrownBy(() -> registrar(sub, "a@example.com", anterior, vigente("privacidad"), IP))
				.hasMessageContaining("Se deben aceptar");
		assertThat(personas(sub)).isZero();
	}

	@Test
	void unaVersionQueAunNoRigeNoSeAceptaTodaviaYLaVigenteSigueSirviendo() throws SQLException {
		UUID actual = vigente("terminos");
		UUID futura = publicar("terminos", 2, "now() + interval '20 days'");

		assertThat(vigente("terminos")).isEqualTo(actual);
		assertThatThrownBy(() -> registrar(nuevoSub(), "a@example.com", futura, vigente("privacidad"), IP))
				.hasMessageContaining("Se deben aceptar");
		assertThat(registrar(nuevoSub())).isNotNull();
	}

	@Test
	void quienYaEstaRegistradoNoSeRegistraOtraVezNiSumaAceptaciones() throws SQLException {
		String sub = nuevoSub();
		UUID persona = registrar(sub);
		publicar("terminos", 2, "now()");

		assertThatThrownBy(() -> registrar(sub)).hasMessageContaining("ya está registrada");

		assertThat(aceptaciones(persona)).isEqualTo(2);
	}

	@Test
	void registrosSimultaneosDeLaMismaPersonaDejanUnoSolo() throws Exception {
		String sub = nuevoSub();
		int hilos = 8;
		ExecutorService pool = Executors.newFixedThreadPool(hilos);
		CountDownLatch salida = new CountDownLatch(1);
		int exitos = 0;
		try {
			List<Future<UUID>> trabajos = new ArrayList<>();
			for (int i = 0; i < hilos; i++) {
				trabajos.add(pool.submit(() -> {
					salida.await();
					return registrar(sub);
				}));
			}
			salida.countDown();
			for (Future<UUID> trabajo : trabajos) {
				try {
					trabajo.get(30, TimeUnit.SECONDS);
					exitos++;
				}
				catch (java.util.concurrent.ExecutionException ex) {
					assertThat(ex.getCause()).hasMessageContaining("ya está registrada");
				}
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(exitos).isEqualTo(1);
		assertThat(personas(sub)).isEqualTo(1);
		assertThat(aceptaciones(resolver(sub))).isEqualTo(2);
	}

	@Test
	void siLaTransaccionDeQuienRegistraFallaNoQuedaNada() throws SQLException {
		// Lo que C14 y C9 necesitan: el registro y lo que venga después se guardan juntos o no se guardan
		String sub = nuevoSub();
		UUID persona;
		try (Connection c = conectar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION)) {
			c.setAutoCommit(false);
			persona = registrar(c, sub, "a@example.com", vigente("terminos"), vigente("privacidad"), IP);
			c.rollback();
		}

		assertThat(personas(sub)).isZero();
		assertThat(aceptaciones(persona)).isZero();
	}

	// ---- Las tablas

	@Test
	void losDocumentosSeLeenSinContextoYSinEstarRegistrado() throws SQLException {
		try (Connection c = conectar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION);
				PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM legal_document");
				ResultSet rs = ps.executeQuery()) {
			assertThat(rs.next()).isTrue();
			assertThat(rs.getInt(1)).isEqualTo(2);
		}
	}

	@Test
	void cadaPersonaVeSoloSusAceptaciones() throws SQLException {
		UUID ana = registrar(nuevoSub());
		registrar(nuevoSub());

		try (Connection c = conectar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION)) {
			c.setAutoCommit(false);
			fijarUsuario(c, ana);
			try (PreparedStatement ps = c.prepareStatement("SELECT user_id FROM legal_acceptance");
					ResultSet rs = ps.executeQuery()) {
				int filas = 0;
				while (rs.next()) {
					assertThat(rs.getObject(1, UUID.class)).isEqualTo(ana);
					filas++;
				}
				assertThat(filas).isEqualTo(2);
			}
			c.rollback();
		}
	}

	@Test
	void leerAceptacionesSinContextoFallaEnLugarDeDevolverCeroFilas() throws SQLException {
		registrar(nuevoSub());

		assertThatThrownBy(() -> comoAplicacion("SELECT * FROM legal_acceptance"))
				.hasMessageContaining("No hay contexto de usuario");
	}

	@Test
	void laAplicacionNoEscribeDocumentosNiAceptaciones() throws SQLException {
		UUID ana = registrar(nuevoSub());

		for (String sql : List.of(
				"INSERT INTO legal_document (kind, version, content) VALUES ('terminos', 9, 'x')",
				"UPDATE legal_document SET content = 'x'",
				"DELETE FROM legal_document",
				"INSERT INTO legal_acceptance (user_id, document_id, ip) SELECT '" + ana
						+ "', id, '203.0.113.1' FROM legal_document LIMIT 1",
				"UPDATE legal_acceptance SET ip = '203.0.113.1'",
				"DELETE FROM legal_acceptance")) {
			assertThatThrownBy(() -> comoAplicacion(sql)).as(sql).hasMessageContaining("permission denied");
		}
	}

	@Test
	void lasAceptacionesSeConservanCompletasAlBorrarALaPersona() throws SQLException {
		UUID persona = registrar(nuevoSub());

		comoDueno("DELETE FROM app_user WHERE id = '" + persona + "'");

		assertThat(texto("SELECT count(*) FROM legal_acceptance WHERE user_id = '" + persona + "' AND ip = '" + IP
				+ "'")).isEqualTo("2");
	}

	@Test
	void unaVersionNoPuedeRegirAntesDePublicarseNiRepetirse() {
		assertThatThrownBy(() -> publicar("terminos", 2, "now() - interval '1 day'"))
				.hasMessageContaining("legal_document_vigencia");
		assertThatThrownBy(() -> publicar("terminos", 1, "now()"))
				.hasMessageContaining("legal_document_una_por_version");
	}

	@Test
	void lasFuncionesDelRegistroFijanSuSearchPathYSoloLasEjecutaLaAplicacion() throws SQLException {
		for (String funcion : List.of("resolver_usuario(text)", "registrar_persona(text,text,uuid,uuid,inet)")) {
			assertThat(texto("SELECT prosecdef || '|' || array_to_string(proconfig, ',') FROM pg_proc "
					+ "WHERE oid = '" + funcion + "'::regprocedure"))
					.startsWith("true|search_path=pg_catalog, public, pg_temp");
			assertThat(texto("SELECT has_function_privilege('contentplan_app', '" + funcion + "', 'EXECUTE') "
					+ "|| '|' || has_function_privilege('public', '" + funcion + "', 'EXECUTE')"))
					.isEqualTo("true|false");
		}
	}

	// ---- Auxiliares

	private static String nuevoSub() {
		return "sub-" + UUID.randomUUID();
	}

	/** Como la API: con el rol de aplicación, en su propia transacción y sin contexto. */
	private static UUID resolver(String sub) throws SQLException {
		try (Connection c = conectar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION);
				PreparedStatement ps = c.prepareStatement("SELECT resolver_usuario(?)")) {
			ps.setString(1, sub);
			try (ResultSet rs = ps.executeQuery()) {
				assertThat(rs.next()).isTrue();
				return rs.getObject(1, UUID.class);
			}
		}
	}

	private static UUID registrar(String sub) throws SQLException {
		return registrar(sub, "a@example.com", vigente("terminos"), vigente("privacidad"), IP);
	}

	private static UUID registrar(String sub, String correo, UUID terminos, UUID privacidad, String ip)
			throws SQLException {
		try (Connection c = conectar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION)) {
			return registrar(c, sub, correo, terminos, privacidad, ip);
		}
	}

	private static UUID registrar(Connection c, String sub, String correo, UUID terminos, UUID privacidad, String ip)
			throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT registrar_persona(?, ?, ?, ?, ?::inet)")) {
			ps.setString(1, sub);
			ps.setString(2, correo);
			ps.setObject(3, terminos);
			ps.setObject(4, privacidad);
			ps.setString(5, ip);
			try (ResultSet rs = ps.executeQuery()) {
				assertThat(rs.next()).isTrue();
				return rs.getObject(1, UUID.class);
			}
		}
	}

	private static UUID vigente(String tipo) throws SQLException {
		return UUID.fromString(texto("SELECT documento_vigente('" + tipo + "')"));
	}

	/** Como lo haría una migración: publica una versión que rige desde el momento indicado. */
	private static UUID publicar(String tipo, int version, String vigencia) throws SQLException {
		UUID id = UUID.randomUUID();
		comoDueno("INSERT INTO legal_document (id, kind, version, content, effective_at) VALUES ('" + id + "', '"
				+ tipo + "', " + version + ", 'texto de prueba', " + vigencia + ")");
		return id;
	}

	private static int personas(String sub) throws SQLException {
		return Integer.parseInt(texto("SELECT count(*) FROM app_user WHERE google_sub = '" + sub + "'"));
	}

	private static int aceptaciones(UUID persona) throws SQLException {
		return Integer.parseInt(texto("SELECT count(*) FROM legal_acceptance WHERE user_id = '" + persona + "'"));
	}

	/** El dueño no está sujeto a RLS en estas tablas: sirve para inspeccionar lo guardado. */
	private static String texto(String sql) throws SQLException {
		try (Connection c = conectar(RolesDePrueba.DUENO, RolesDePrueba.CLAVE_DUENO);
				PreparedStatement ps = c.prepareStatement(sql);
				ResultSet rs = ps.executeQuery()) {
			assertThat(rs.next()).isTrue();
			return rs.getString(1);
		}
	}

	private static void comoDueno(String sql) throws SQLException {
		ejecutar(RolesDePrueba.DUENO, RolesDePrueba.CLAVE_DUENO, sql);
	}

	private static void comoAplicacion(String sql) throws SQLException {
		ejecutar(RolesDePrueba.APLICACION, RolesDePrueba.CLAVE_APLICACION, sql);
	}

	private static void ejecutar(String usuario, String clave, String sql) throws SQLException {
		try (Connection c = conectar(usuario, clave); PreparedStatement ps = c.prepareStatement(sql)) {
			ps.execute();
		}
	}

	private static void fijarUsuario(Connection c, UUID usuario) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT set_config('app.user_id', ?, true)")) {
			ps.setString(1, usuario.toString());
			ps.execute();
		}
	}

	private static Connection conectar(String usuario, String clave) throws SQLException {
		return DriverManager.getConnection(base.getJdbcUrl(), usuario, clave);
	}

}

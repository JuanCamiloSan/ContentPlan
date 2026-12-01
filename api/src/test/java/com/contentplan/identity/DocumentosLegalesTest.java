package com.contentplan.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;

import com.contentplan.IdentidadDePrueba;
import com.contentplan.PostgresIntegrationTest;
import com.contentplan.security.TokensDePrueba;

/** C12a: los documentos vigentes se pueden leer antes de registrarse, y leerlos no guarda nada. */
class DocumentosLegalesTest extends PostgresIntegrationTest {

	@LocalServerPort
	private int port;

	@Test
	void unaPersonaSinRegistrarLeeLosDocumentosVigentesSinQueSeGuardeNada() {
		String sub = "persona-" + UUID.randomUUID();

		List<Map<String, Object>> documentos = TokensDePrueba.clienteAutenticado(port, sub).get()
				.uri("/documentos-legales").retrieve().body(new ParameterizedTypeReference<>() {
				});

		assertThat(documentos).extracting(d -> d.get("tipo")).containsExactly("terminos", "privacidad");
		assertThat(documentos).allSatisfy(d -> {
			assertThat(d.get("id")).isNotNull();
			assertThat((String) d.get("contenido")).isNotBlank();
		});
		assertThat(IdentidadDePrueba.contarPersonas(sub)).isZero();
	}

	@Test
	void sinTokenSeRechaza() {
		HttpStatus estado = (HttpStatus) TokensDePrueba.clienteSinToken(port).get().uri("/documentos-legales")
				.exchange((req, res) -> res.getStatusCode());

		assertThat(estado).isEqualTo(HttpStatus.UNAUTHORIZED);
	}

}

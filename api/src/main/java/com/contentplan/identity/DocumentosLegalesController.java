package com.contentplan.identity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.contentplan.tenancy.SinRegistro;

/**
 * Los documentos que hay que aceptar para registrarse (C12a, ADR 0007). Se pueden leer sin estar
 * registrado, pero con token, como el resto de la API. Qué versión rige lo decide la misma función de la
 * base que usa el registro, así que lo que se muestra es lo que se puede aceptar.
 */
@RestController
@RequestMapping("/documentos-legales")
@SinRegistro
class DocumentosLegalesController {

	private final JdbcTemplate jdbc;

	DocumentosLegalesController(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** La versión vigente de cada documento. */
	@GetMapping
	@Transactional(readOnly = true)
	public List<DocumentoLegal> vigentes() {
		return jdbc.query("SELECT id, kind, version, content, effective_at FROM legal_document "
				+ "WHERE id IN (documento_vigente('terminos'), documento_vigente('privacidad')) ORDER BY kind DESC",
				(rs, fila) -> new DocumentoLegal(rs.getObject("id", UUID.class), rs.getString("kind"),
						rs.getInt("version"), rs.getString("content"),
						rs.getObject("effective_at", OffsetDateTime.class).toInstant()));
	}

}

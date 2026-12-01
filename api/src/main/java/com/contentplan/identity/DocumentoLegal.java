package com.contentplan.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * Una versión de los términos o de la política de privacidad (C12a).
 *
 * @param id lo que se envía al registrarse como prueba de qué se aceptó
 * @param tipo {@code terminos} o {@code privacidad}
 */
record DocumentoLegal(UUID id, String tipo, int version, String contenido, Instant vigenteDesde) {

}

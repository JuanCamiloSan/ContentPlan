package com.contentplan.tenancy;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marca un endpoint al que puede llamar una persona con un token válido aunque no esté registrada
 * (ADR 0007). Hoy es leer los documentos legales; C14 le suma el registro. Las personas ya registradas
 * también pueden llamarlo. Todo lo que no lleve esta marca queda cerrado para quien no se ha registrado:
 * {@link ExigeWorkspaceInterceptor}.
 *
 * Un endpoint marcado no puede dar por hecho que hay usuario ni workspace en el contexto, y no debe
 * guardar nada de la persona salvo por el registro con sus aceptaciones.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.METHOD, ElementType.TYPE })
public @interface SinRegistro {

}

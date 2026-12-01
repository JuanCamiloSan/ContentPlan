# ADR 0007 — Aceptación de términos en el registro y cambios de política

- **Estado:** aceptada
- **Fecha:** 2026-12-01
- **Origen:** revisión del bloque C con el dueño del producto; modifica el registro descrito en el [ADR 0006](0006-registro-abierto-administrador-de-plataforma-y-buzon.md)

## Contexto

C4 registra a la persona (`sub` de Google y correo) con su primera petición autenticada, antes de que acepte nada. El dueño del producto quiere que quien no acepte los términos no quede registrado. La Ley 1581 de 2012 pide autorización previa para tratar datos personales.

Además, los términos y la política cambiarán, y no hay correo en el MVP ([ADR 0006](0006-registro-abierto-administrador-de-plataforma-y-buzon.md)).

## Decisión

### 1. No se guarda nada de la persona hasta que acepte

La persona inicia sesión con Google y la API valida el token, pero no crea ninguna fila. Mientras no esté registrada solo puede leer los documentos legales y enviar el registro.

El formulario lleva dos casillas separadas, términos y privacidad. Una sola transacción crea la persona, sus dos aceptaciones y su workspace (C14) o su pertenencia por invitación (C9). Si algo falla, no queda nada. La regla la imponen el backend y la base, no el botón deshabilitado.

`resolver_usuario` pasa a solo buscar. El cambio va en una migración nueva; `V6` no se edita.

### 2. Documentos versionados

Cada versión de los términos y de la política es una fila con su fecha de publicación y su fecha de vigencia. Una versión nueva se publica con una migración. La vigencia es al menos **15 días** posterior a la publicación; la primera versión de cada documento rige desde que se publica, porque no hay a quién avisar.

Quien se registra durante esos 15 días acepta la versión vigente y recibe el aviso de la siguiente como los demás.

### 3. Un cambio se avisa, no bloquea

- La API crea el aviso en el buzón la primera vez que la persona entra después de la publicación, marcado como importante, con el `Notificador` de C6. Uno por versión en cada workspace donde entre, también si hay peticiones simultáneas.
- No hay pantalla de bloqueo. Los términos dirán expresamente que seguir usando el servicio desde la fecha de vigencia equivale a aceptar la versión nueva.

### 4. Excepción: cambia la finalidad del tratamiento de datos

Cuando una versión nueva de la política cambie **para qué** se tratan los datos, no basta el uso continuado: se pide una casilla de aceptación para la función nueva. Quien no la marque sigue usando lo demás.

El decreto reglamentario de la Ley 1581 (Decreto 1377 de 2013, artículo 7, compilado en el Decreto 1074 de 2015) dice que el silencio no puede asimilarse a una conducta inequívoca. Que un cambio de finalidad exige una autorización nueva (artículo 5) no se ha verificado contra el texto oficial. Ambos puntos debe revisarlos quien redacte los textos legales.

Esta casilla **no se construye en el bloque C**. Se hace cuando exista el primer cambio de finalidad, previsiblemente con la IA de la Fase 3, y antes de activar esa función.

### 5. Tablas sin `workspace_id`

La aceptación ocurre antes de que exista un workspace. `legal_document` (las versiones) y `legal_acceptance` (usuario, documento, versión, fecha e IP) son excepciones a la regla de que toda tabla lleva `workspace_id`. Nacen con RLS en su migración: las aceptaciones, visibles solo para su dueño; los documentos, de solo lectura y legibles sin estar registrado. La aplicación no las escribe directamente: la aceptación entra por la función de registro. Las excepciones se agregan a la lista de `PoliticasRlsTest`.

### 6. Las aceptaciones se conservan

Borrar a una persona no borra sus aceptaciones: usuario, documento, versión, fecha e IP quedan completos como prueba. `legal_acceptance` no lleva llave foránea a `app_user`, igual que `audit_log`, para que la prueba no bloquee el borrado de la cuenta. Después del borrado, el usuario queda como un identificador que ya no apunta a nadie; la IP sigue guardada.

Los términos y la política de privacidad deben decirlo. La IP es un dato personal y la persona puede pedir que se eliminen sus datos: quien redacte los textos debe confirmar que esta conservación es válida y por cuánto tiempo. Una cláusula por sí sola puede no bastar.

## Alternativas descartadas

| Alternativa | Razón |
| --- | --- |
| Crear la cuenta y dejarla sin activar hasta que acepte | Guarda datos de quien nunca aceptó |
| Bloquear el acceso hasta aceptar cada versión nueva | Frena a un cliente con un video por aprobar; descartado por el dueño |
| Distinguir cambios menores (aviso) y de fondo (bloqueo) | Descartado por el dueño junto con el bloqueo |
| Insertar de golpe los avisos de todas las personas | `notification` tiene `FORCE`: exigiría cambiar el contexto de workspace dentro de la base, fuera del punto único del [ADR 0003](0003-contexto-de-sesion-y-roles-de-postgres.md) |

## Consecuencias

- C4 cambia: `ResolutorDeContexto` debe admitir a una persona autenticada que no está registrada, y sus pruebas se ajustan.
- C12 se divide en C12a (registro con aceptación) y C12b (versiones y aviso). C12a va antes de C14 y C9, que comparten el registro.
- Como prueba quedan la aceptación inicial, que incluye la cláusula de uso continuado, y el aviso con su fecha de lectura. No hay aceptación expresa de las versiones posteriores. Quien no entre durante los 15 días verá el aviso al volver, quizá ya vigente.
- Se puede construir y probar con textos provisionales. Los reales deben existir antes de que entre cualquier persona real.
- Los términos deben avisar que las aceptaciones se conservan (decisión 6).

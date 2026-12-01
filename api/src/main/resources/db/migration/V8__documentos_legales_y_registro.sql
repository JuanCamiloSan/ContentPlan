-- Registro con aceptación de términos (C12a, ADR 0007).
--
-- No se guarda nada de una persona hasta que acepta los términos y la política de privacidad:
-- resolver_usuario pasa a solo buscar, y la única puerta para crear a alguien es registrar_persona,
-- que exige las dos aceptaciones.
--
-- legal_document y legal_acceptance son excepciones a la regla de que toda tabla lleva workspace_id:
-- la aceptación ocurre antes de que exista un workspace. Llevan RLS y no FORCE, porque la función
-- SECURITY DEFINER y las migraciones corren como dueño. La aplicación solo las lee.

CREATE TABLE legal_document (
    id           uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    kind         text        NOT NULL CHECK (kind IN ('terminos', 'privacidad')),
    version      integer     NOT NULL CHECK (version > 0),
    content      text        NOT NULL CHECK (btrim(content) <> ''),
    published_at timestamptz NOT NULL DEFAULT now(),
    -- Desde cuándo rige. La anticipación mínima de 15 días llega en C12b
    effective_at timestamptz NOT NULL DEFAULT now(),
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT legal_document_una_por_version UNIQUE (kind, version),
    CONSTRAINT legal_document_vigencia CHECK (effective_at >= published_at)
);

CREATE TABLE legal_acceptance (
    id          uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    -- Sin llave foránea a app_user a propósito: la prueba se conserva aunque se borre a la persona
    user_id     uuid        NOT NULL,
    -- El documento y la versión exactos que se aceptaron
    document_id uuid        NOT NULL REFERENCES legal_document (id),
    -- Dato personal: nunca va a los logs
    ip          inet        NOT NULL,
    -- Cuándo se aceptó
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT legal_acceptance_una_por_documento UNIQUE (user_id, document_id)
);

ALTER TABLE legal_document ENABLE ROW LEVEL SECURITY;
ALTER TABLE legal_acceptance ENABLE ROW LEVEL SECURITY;

-- Los documentos son públicos: hay que poder leerlos antes de estar registrado, sin contexto
CREATE POLICY lectura_publica ON legal_document FOR SELECT
    USING (true);

-- Cada persona ve solo sus aceptaciones; sin contexto falla en lugar de devolver cero filas
CREATE POLICY propias ON legal_acceptance FOR SELECT
    USING (user_id = current_user_id());

-- V3 concede DML por defecto. Las versiones se publican con una migración y las aceptaciones entran
-- por registrar_persona: ninguna ruta de la API puede inventarlas, cambiarlas ni borrarlas
REVOKE INSERT, UPDATE, DELETE ON legal_document, legal_acceptance FROM contentplan_app;

-- Textos PROVISIONALES para construir y probar. Los reales deben publicarse antes de que entre
-- cualquier persona real (ADR 0007).
INSERT INTO legal_document (kind, version, content) VALUES
    ('terminos', 1, 'TEXTO PROVISIONAL, sin validez legal. Términos y condiciones de ContentPlan.'),
    ('privacidad', 1, 'TEXTO PROVISIONAL, sin validez legal. Política de privacidad de ContentPlan.');

-- La versión que rige hoy de cada documento. La usan el registro y la API, para que no discrepen.
CREATE FUNCTION documento_vigente(p_kind text) RETURNS uuid
LANGUAGE sql STABLE
SET search_path = pg_catalog, public, pg_temp AS $$
    SELECT id FROM public.legal_document
    WHERE kind = p_kind AND effective_at <= now()
    ORDER BY version DESC
    LIMIT 1
$$;

-- Antes (V6) creaba a la persona en su primera petición. Ahora solo traduce el "sub" al uuid y
-- devuelve NULL si no está registrada. Ya no necesita el correo.
DROP FUNCTION resolver_usuario(text, text);

CREATE FUNCTION resolver_usuario(p_google_sub text) RETURNS uuid
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE
    v_sub text := btrim(p_google_sub);
    v_id  uuid;
BEGIN
    IF v_sub IS NULL OR v_sub = '' THEN
        RAISE EXCEPTION 'Identidad incompleta' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    SELECT id INTO v_id FROM public.app_user WHERE google_sub = v_sub;
    RETURN v_id;
END $$;

-- Crea a la persona junto con sus dos aceptaciones. Quien la llama pasa los ids de los documentos
-- que la persona vio y aceptó; si ya no son los vigentes, se rechaza para que acepte lo actual.
-- Todo ocurre en la transacción de quien llama: C14 y C9 la combinan con el workspace o la
-- pertenencia, y si algo falla no queda nada.
-- El sub y el correo deben salir de un token ya validado; esta función no vuelve a verificarlos.
CREATE FUNCTION registrar_persona(p_google_sub text, p_email text, p_terminos uuid, p_privacidad uuid,
                                  p_ip inet) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public, pg_temp AS $$
DECLARE
    v_sub   text := btrim(p_google_sub);
    v_email text := lower(btrim(p_email));
    v_id    uuid;
BEGIN
    IF v_sub IS NULL OR v_sub = '' OR v_email IS NULL OR v_email = '' OR p_ip IS NULL THEN
        RAISE EXCEPTION 'Identidad incompleta' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    -- IS DISTINCT FROM: un NULL (casilla sin marcar) también se rechaza
    IF p_terminos IS DISTINCT FROM public.documento_vigente('terminos')
            OR p_terminos IS NULL
            OR p_privacidad IS DISTINCT FROM public.documento_vigente('privacidad')
            OR p_privacidad IS NULL THEN
        RAISE EXCEPTION 'Se deben aceptar los términos y la política de privacidad vigentes'
            USING ERRCODE = 'check_violation';
    END IF;

    -- Dos registros simultáneos de la misma persona: el UNIQUE de google_sub deja pasar uno solo
    INSERT INTO public.app_user (google_sub, email) VALUES (v_sub, v_email)
    ON CONFLICT (google_sub) DO NOTHING
    RETURNING id INTO v_id;
    IF v_id IS NULL THEN
        RAISE EXCEPTION 'La persona ya está registrada' USING ERRCODE = 'unique_violation';
    END IF;

    INSERT INTO public.legal_acceptance (user_id, document_id, ip)
    VALUES (v_id, p_terminos, p_ip), (v_id, p_privacidad, p_ip);
    RETURN v_id;
END $$;

-- Por defecto PostgreSQL concede EXECUTE a todos los roles. Solo la aplicación las necesita.
REVOKE ALL ON FUNCTION documento_vigente(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION resolver_usuario(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION registrar_persona(text, text, uuid, uuid, inet) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION documento_vigente(text) TO contentplan_app;
GRANT EXECUTE ON FUNCTION resolver_usuario(text) TO contentplan_app;
GRANT EXECUTE ON FUNCTION registrar_persona(text, text, uuid, uuid, inet) TO contentplan_app;

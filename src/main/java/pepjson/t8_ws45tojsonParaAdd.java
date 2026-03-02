package pepjson;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public class t8_ws45tojsonParaAdd {

    public final ObjectMapper mapper;

    private static final String PUBLIC_PREFIX = "public://migracion_procesos/";

    /**
     * ÚNICOS valores permitidos en salida para field_taxo_oep.
     */
    private static final Set<String> VALID_OEP_VALUES = new HashSet<>(Arrays.asList(
            "2016",
            "2017",
            "2017-ESTABILIZACIÓN",
            "2017-ESTABILIZACIÓN-TREBEP",
            "2018",
            "2019",
            "2019-ESTABILIZACIÓN",
            "2019-ESTABILIZACIÓN-TREBEP",
            "2020",
            "2021",
            "2022",
            "2022-ESTABILIZACIÓN",
            "2023",
            "2023-ESTABILIZACIÓN",
            "2024",
            "2024-TREBEP",
            "2025"
    ));

    /**
     * A estos años NO se les puede AÑADIR automáticamente "-ESTABILIZACIÓN",
     * aunque el título/slug indique estabilización.
     *
     * OJO: si el valor de entrada YA trae "-ESTABILIZACIÓN" (p.ej. "2019-ESTABILIZACIÓN"),
     * se respeta; lo que se evita es la auto-transformación desde el año base.
     */
    private static final Set<String> YEARS_NO_AUTO_ESTABILIZACION = new HashSet<>(Arrays.asList(
            "2016", "2018", "2019", "2020", "2021", "2023", "2024", "2025"
    ));

    public t8_ws45tojsonParaAdd() {
        this.mapper = new ObjectMapper(new JsonFactory().enable(JsonParser.Feature.ALLOW_COMMENTS));
    }

    public ArrayNode transform(InputStream in, long startNid) throws IOException {
        JsonNode root = mapper.readTree(in);
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("El JSON de entrada debe ser un ARRAY de objetos.");
        }

        ArrayNode output = mapper.createArrayNode();
        long nid = startNid;

        for (JsonNode item : root) {

            // FILTRO: eliminar items que no tengan al menos un año (numérico) >= 2016 en field_taxo_oep
            if (!hasAnyOepYearAtLeast(item, 2016)) {
                continue;
            }

            ObjectNode out = mapper.createObjectNode();

            boolean isEstabilizacion = isEstabilizacion(item);

            // -----------------
            // ORDEN requerido:
            // nid, cuerpo, especialidad, tipopersonal, oeps, ...
            // -----------------
            out.put("nid", String.valueOf(nid));

            // cuerpo / especialidad (justo después de nid)
            if (item.hasNonNull("cuerpo")) out.put("cuerpo", item.get("cuerpo").asText());
            else out.set("cuerpo", NullNode.getInstance());

            if (item.hasNonNull("especialidad")) out.put("especialidad", item.get("especialidad").asText());
            else out.set("especialidad", NullNode.getInstance());

            // tipopersonal
            String tipoPersonal = buildTipoPersonal(item);
            if (tipoPersonal == null) out.set("tipopersonal", NullNode.getInstance());
            else out.put("tipopersonal", tipoPersonal);

            // acceso (NUEVO) -> se extrae desde item.titulo (origen)
            String acceso = extractAccesoFromTitulo(text(item, "titulo"));
            if (acceso == null) out.set("acceso", NullNode.getInstance());
            else out.put("acceso", acceso);

            out.set("created", NullNode.getInstance());
            out.set("changed", NullNode.getInstance());

            // field_taxo_oep: NUEVAS REGLAS
            ArrayNode fieldTaxoOep = buildOep(item, isEstabilizacion);
            out.set("field_taxo_oep", fieldTaxoOep);

            // oeps (string con valores separados por coma)
            String oeps = buildOepsString(fieldTaxoOep);
            if (oeps == null || oeps.isBlank()) out.set("oeps", NullNode.getInstance());
            else out.put("oeps", oeps);

            // field_taxo_acceso (como lo teníamos: parent por defecto Ordinaria; si estabilización -> Estabilización)
            ArrayNode fieldTaxoAcceso = buildAcceso(item, isEstabilizacion);
            out.set("field_taxo_acceso", fieldTaxoAcceso);

            // REGLA OBLIGATORIA:
            // Si field_taxo_acceso = Estabilización -> Libre y existe 2022 (base) en OEP,
            // se fuerza a 2022-ESTABILIZACIÓN (tanto array como string).
            enforce2022EstabilizacionIfNeeded(out, fieldTaxoAcceso);

            // field_taxo_personal: presente pero vacío (no definido aún)
            out.set("field_taxo_personal", mapper.createArrayNode());

            // path.alias: presente
            ObjectNode path = mapper.createObjectNode();
            path.put("alias", "/organismos/iaap/areas/empleo-publico/procesos-selectivos/detalle/" + nid + ".html");
            out.set("path", path);

            // n_vacancies_total: meta["Número de plazas"]
            String plazas = getMeta(item, "Número de plazas");
            if (plazas == null || plazas.isBlank()) out.set("n_vacancies_total", NullNode.getInstance());
            else out.put("n_vacancies_total", plazas.trim());

            // field_taxo_estado: meta["Estado"] con regla Fin*
            out.set("field_taxo_estado", buildEstado(item));

            // Campos presentes pero sin valor
            out.set("n_vacancies_general", NullNode.getInstance());
            out.set("n_vacancies_disability", NullNode.getInstance());
            out.set("n_vacancies_intellectual_disability", NullNode.getInstance());
            out.set("n_vacancies_illness", NullNode.getInstance());

            // call + monitoring
            out.set("call", buildCall(item));
            out.set("monitoring", buildMonitoring(item));

            output.add(out);
            nid++;
        }

        return output;
    }

    public ArrayNode transform(InputStream in) throws IOException {
        return transform(in, 1L);
    }

    // ----------------- Builders -----------------

    /**
     * field_taxo_oep reglas:
     * - Solo se permiten los valores de VALID_OEP_VALUES.
     * - Si el item es de estabilización (por título/slug), SOLO se auto-añade "-ESTABILIZACIÓN" para
     *   los años que NO estén en YEARS_NO_AUTO_ESTABILIZACION y únicamente si el valor viene como año base.
     *     - 2017 -> 2017-ESTABILIZACIÓN + 2017-ESTABILIZACIÓN-TREBEP
     *     - 2022 -> 2022-ESTABILIZACIÓN
     * - Para años en YEARS_NO_AUTO_ESTABILIZACION no se hace transformación de estabilización aunque el item lo sea.
     * - Caso especial (rama NO estabilización): 2024 -> añadir también 2024-TREBEP.
     */
    private ArrayNode buildOep(JsonNode item, boolean isEstabilizacion) {
        ArrayNode outOep = mapper.createArrayNode();

        JsonNode oep = item.get("field_taxo_oep");
        if (oep == null || !oep.isArray()) return outOep;

        // Título efectivo (en algunos inputs "titulo" viene con el valor de "opcion")
        String tituloEfectivo = getTituloEfectivo(item);
        boolean tituloConcursoYEst = containsIgnoreCase(tituloEfectivo, "concurso")
                && containsIgnoreCase(tituloEfectivo, "Estabilización");

        // Usamos set ordenado para evitar duplicados y mantener orden de entrada.
        LinkedHashSet<String> values = new LinkedHashSet<>();

        for (JsonNode e : oep) {
            String raw = getOepAsString(e);
            if (raw == null || raw.isBlank()) continue;

            String normalized = normalizeOepValue(raw);
            if (normalized == null) continue;

            // normalizeOepValue devuelve siempre algo que empieza por el año (4 dígitos)
            String year = normalized.substring(0, 4);
            boolean alreadyHasEst = normalized.contains("-ESTABILIZACIÓN");
            boolean alreadyHasTrebep = normalized.contains("-TREBEP");


            // Caso especial: año 2023 + título contiene "concurso" y "Estabilización" => forzar 2023-ESTABILIZACIÓN
            // (No dependemos de meta; el año sale del propio field_taxo_oep)
            if ("2023".equals(year) && tituloConcursoYEst && !alreadyHasEst && !alreadyHasTrebep) {
                values.add("2023-ESTABILIZACIÓN");
                continue;
            }

            // Rama de auto-estabilización (por año)
            boolean canAutoEst = isEstabilizacion
                    && !YEARS_NO_AUTO_ESTABILIZACION.contains(year)
                    && !alreadyHasEst
                    && !alreadyHasTrebep;

            if (canAutoEst) {
                // En estabilización, SIEMPRE respetamos el año ordinario (base) y además añadimos
                // los sufijos correspondientes según año.
                values.add(year);
                if ("2017".equals(year)) {
                    values.add("2017-ESTABILIZACIÓN");
                    values.add("2017-ESTABILIZACIÓN-TREBEP");
                    continue;
                }
                if ("2022".equals(year)) {
                    values.add("2022-ESTABILIZACIÓN");
                    continue;
                }
                // Si llegase otro año, no inventamos valores fuera del catálogo
                values.add(normalized);
                continue;
            }

            // No hay transformación de estabilización: copiamos el valor normalizado.
            values.add(normalized);

            // Caso especial 2024: siempre debe salir también 2024-TREBEP, respetando el año base.
            // - Si entra "2024" => añadimos "2024-TREBEP".
            // - Si entra "2024-TREBEP" => garantizamos que también esté "2024".
            if ("2024".equals(year)) {
                values.add("2024");
                values.add("2024-TREBEP");
            }
        }

        // Filtrar a valores válidos y construir salida
        for (String v : values) {
            if (!VALID_OEP_VALUES.contains(v)) continue;
            ObjectNode n = mapper.createObjectNode();
            n.put("oep", v);
            outOep.add(n);
        }

        return outOep;
    }

private ArrayNode buildAcceso(JsonNode item, boolean isEstabilizacion) {
    ArrayNode arr = mapper.createArrayNode();
    ObjectNode acceso = mapper.createObjectNode();

    // modalidad (antes iba en access, ahora debe ir en parent[0].access)
    String modalidad = text(item, "modalidad");
    String modalidadMapped = mapModalidad(modalidad); // "Libre" / "Promoción interna"

    // parentAccess (antes iba en parent, ahora debe ir en access)
    String parentAccess = isEstabilizacion ? "Estabilización" : "Ordinaria";

    // SWAP: access <- parentAccess
    acceso.put("access", parentAccess);

    // SWAP: parent[0].access <- modalidadMapped
    ObjectNode parentObj = mapper.createObjectNode();
    parentObj.put("access", modalidadMapped);
    ArrayNode parentArr = mapper.createArrayNode();
    parentArr.add(parentObj);

    acceso.set("parent", parentArr);
    arr.add(acceso);

    return arr;
}

    private ArrayNode buildEstado(JsonNode item) {
        ArrayNode arr = mapper.createArrayNode();

        String estado = getMeta(item, "Estado");
        if (estado == null) estado = "";

        boolean finalizado = startsWithIgnoreCase(estado, "Fin")
                || containsIgnoreCase(estado, "Fin convocatoria");

        ObjectNode estadoObj = mapper.createObjectNode();

        if (finalizado) {
            ObjectNode parent = mapper.createObjectNode();
            parent.put("status", "Proceso selectivo finalizado");

            ArrayNode parentArr = mapper.createArrayNode();
            parentArr.add(parent);

            estadoObj.set("parent", parentArr);
            estadoObj.put("status", "Cierre");
        } else {
            ObjectNode parent = mapper.createObjectNode();
            parent.put("status", "Proceso selectivo en curso");

            ArrayNode parentArr = mapper.createArrayNode();
            parentArr.add(parent);

            estadoObj.set("parent", parentArr);
            estadoObj.put("status", estado.trim());
        }

        arr.add(estadoObj);
        return arr;
    }

    private ArrayNode buildCall(JsonNode item) {
        ArrayNode arr = mapper.createArrayNode();
        ObjectNode call = mapper.createObjectNode();

        String convocatoria = getMeta(item, "Convocatoria");
        call.put("title", convocatoria != null ? convocatoria : "");

        String uri = "";
        JsonNode docs = item.get("documentos");
        if (docs != null && docs.isArray() && docs.size() > 0) {
            JsonNode first = docs.get(0);
            String nombre = first.hasNonNull("nombre") ? first.get("nombre").asText() : "";
            if (containsIgnoreCase(nombre, "Convocatoria")) {
                // uri desde "nueva_ruta" + prefijo public://migracion_procesos/
                uri = buildPublicUriFromNuevaRuta(first);
            }
        }

        // Fallback: si no hay uri (o queda vacío por la lógica anterior),
        // usamos convocatoria_enlace (normalmente URL completa a eBOJA)
        if (uri == null || uri.isBlank()) {
            String enlace = text(item, "convocatoria_enlace");
            if (enlace != null && !enlace.isBlank()) {
                uri = enlace.trim();
            }
        }

        call.put("uri", uri);

        arr.add(call);
        return arr;
    }

    private ArrayNode buildMonitoring(JsonNode item) {
        ArrayNode arr = mapper.createArrayNode();
        JsonNode docs = item.get("documentos");
        if (docs == null || !docs.isArray()) return arr;

        for (JsonNode d : docs) {
            String nombre = d.hasNonNull("nombre") ? d.get("nombre").asText() : "";

            ObjectNode mon = mapper.createObjectNode();
            mon.put("title", nombre);
            mon.set("questionnaire", NullNode.getInstance());
            mon.put("source", classifySource(nombre));

            ObjectNode link = mapper.createObjectNode();
            // AHORA: uri desde "nueva_ruta" + prefijo public://migracion_procesos/
            link.put("uri", buildPublicUriFromNuevaRuta(d));
            mon.set("field_link_doc_url", link);

            arr.add(mon);
        }
        return arr;
    }

    // ----------------- NUEVOS Helpers (tipopersonal + oeps) -----------------

    /**
     * "tipopersonal":
     * - "funcionario" si meta["Tipo de acceso"] contiene "Personal Funcionario"
     * - "laboral" si meta["Tipo de acceso"] contiene "Personal Laboral"
     * - null si no aplica
     */
    private String buildTipoPersonal(JsonNode item) {
        String tipoAcceso = getMeta(item, "Tipo de acceso");
        if (tipoAcceso == null || tipoAcceso.isBlank()) return null;

        if (containsIgnoreCase(tipoAcceso, "Personal Funcionario")) return "funcionario";
        if (containsIgnoreCase(tipoAcceso, "Personal Laboral")) return "laboral";

        return null;
    }

    /**
     * Construye "oeps" como string con coma+espacio:
     * "2018, 2017, 2017-ESTABILIZACIÓN, ..."
     */
    private String buildOepsString(ArrayNode fieldTaxoOep) {
        if (fieldTaxoOep == null || fieldTaxoOep.isEmpty()) return "";

        LinkedHashSet<String> values = new LinkedHashSet<>();
        for (JsonNode n : fieldTaxoOep) {
            if (n == null || !n.isObject()) continue;
            JsonNode v = n.get("oep");
            if (v != null && !v.isNull()) {
                String s = v.asText();
                if (s != null && !s.isBlank()) values.add(s.trim());
            }
        }
        if (values.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String v : values) {
            if (!first) sb.append(", ");
            sb.append(v);
            first = false;
        }
        return sb.toString();
    }

    // ----------------- Helpers existentes -----------------

    /**
     * Devuelve el valor de "oep" como String, soportando texto y numérico.
     */
    private String getOepAsString(JsonNode entry) {
        if (entry == null || entry.isNull()) return null;
        JsonNode oepNode = entry.get("oep");
        if (oepNode == null || oepNode.isNull()) return null;

        if (oepNode.isTextual()) return oepNode.asText().trim();
        if (oepNode.isInt() || oepNode.isLong()) return String.valueOf(oepNode.asInt());

        // fallback (por si llega como otro tipo)
        return oepNode.asText().trim();
    }

    /**
     * Normaliza entradas tipo:
     *  - "2017" -> "2017"
     *  - "2017-ESTABILIZACIÓN-ESTABILIZACIÓN" -> "2017-ESTABILIZACIÓN"
     *  - "2024 - TREBEP" -> "2024-TREBEP"
     *
     * Reconstruye un valor canónico en base a: año + flags (ESTABILIZACIÓN / TREBEP).
     */
    private String normalizeOepValue(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;

        Integer year = extractYearFromText(s);
        if (year == null) return null;

        String y = String.valueOf(year);

        boolean hasEst = containsIgnoreCase(s, "estabiliz");
        boolean hasTrebep = containsIgnoreCase(s, "trebep");

        if (hasEst && hasTrebep) return y + "-ESTABILIZACIÓN-TREBEP";
        if (hasEst) return y + "-ESTABILIZACIÓN";
        if (hasTrebep) return y + "-TREBEP";
        return y;
    }

    /** Extrae el primer bloque de 4 dígitos de un texto. */
    private Integer extractYearFromText(String s) {
        if (s == null) return null;
        for (int i = 0; i <= s.length() - 4; i++) {
            char c0 = s.charAt(i);
            char c1 = s.charAt(i + 1);
            char c2 = s.charAt(i + 2);
            char c3 = s.charAt(i + 3);
            if (Character.isDigit(c0) && Character.isDigit(c1) && Character.isDigit(c2) && Character.isDigit(c3)) {
                try {
                    return Integer.parseInt(s.substring(i, i + 4));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private String buildPublicUriFromNuevaRuta(JsonNode doc) {
        if (doc == null) return "";

        String nr = doc.hasNonNull("nueva_ruta") ? doc.get("nueva_ruta").asText() : "";
        if (nr == null || nr.isBlank()) return "";

        nr = nr.trim();

        // Si ya viene como "public://...", lo respetamos
        if (nr.startsWith("public://")) return nr;

        // Evitar doble "/" si viene con barra inicial
        if (nr.startsWith("/")) nr = nr.substring(1);

        return PUBLIC_PREFIX + nr;
    }

    private boolean isEstabilizacion(JsonNode item) {
        String titulo = text(item, "titulo");
        String slug = text(item, "slug");

        // 1) Señal clásica: título/slug contienen estabilización.
        if (containsIgnoreCase(titulo, "Estabilizac") || containsIgnoreCase(slug, "Estabilizac")) {
            return true;
        }

        // 2) Casuística "Ordinaria y estabilización": puede venir reflejada en uris/títulos de call/monitoring.
        // Como en la entrada aún no existen call/monitoring construidos, miramos las fuentes:
        // - convocatoria_enlace
        // - meta["Convocatoria"]
        // - documentos[].nueva_ruta
        // - documentos[].nombre
        if (containsOrdinariaEstabilizacion(text(item, "convocatoria_enlace"))) return true;
        if (containsOrdinariaEstabilizacion(getMeta(item, "Convocatoria"))) return true;

        JsonNode docs = item.get("documentos");
        if (docs != null && docs.isArray()) {
            for (JsonNode d : docs) {
                String nr = d.hasNonNull("nueva_ruta") ? d.get("nueva_ruta").asText() : null;
                String nombre = d.hasNonNull("nombre") ? d.get("nombre").asText() : null;
                if (containsOrdinariaEstabilizacion(nr) || containsOrdinariaEstabilizacion(nombre)) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Detecta el caso "ordinaria" + "estabilización" en una cadena, ignorando tildes, mayúsculas
     * y separadores (espacios, guiones, barras, etc.).
     */
    private boolean containsOrdinariaEstabilizacion(String s) {
        if (s == null || s.isBlank()) return false;
        String k = normalizeKey(s);
        // Contener ambas palabras (no exigimos contigüidad exacta porque puede ser "ordinaria y estabilización").
        return k.contains("ordinaria") && k.contains("estabilizacion");
    }

    /** Normaliza a minúsculas, sin tildes y dejando solo letras y números. */
    private String normalizeKey(String s) {
        if (s == null) return "";
        String lower = s.trim().toLowerCase(Locale.ROOT);
        String n = Normalizer.normalize(lower, Normalizer.Form.NFD);
        n = n.replaceAll("\\p{M}+", "");
        // Mantener alfanumérico para que "ordinaria-estabilizacion" y "ordinaria/estabilizacion" coincidan.
        return n.replaceAll("[^a-z0-9]", "");
    }

    /**
     * Devuelve true si existe al menos un valor de año (numérico) >= minYear dentro de field_taxo_oep.
     * Soporta:
     * - oep numérico (int/long)
     * - oep textual con año embebido (p.ej. "2019-ESTABILIZACIÓN", "2023")
     */
    private boolean hasAnyOepYearAtLeast(JsonNode item, int minYear) {
        JsonNode oepArr = item.get("field_taxo_oep");
        if (oepArr == null || !oepArr.isArray()) return false;

        for (JsonNode e : oepArr) {
            Integer year = extractYearFromOepEntry(e);
            if (year != null && year >= minYear) return true;
        }
        return false;
    }

    private Integer extractYearFromOepEntry(JsonNode entry) {
        if (entry == null || entry.isNull()) return null;

        JsonNode oepNode = entry.get("oep");
        if (oepNode == null || oepNode.isNull()) return null;

        // Caso 1: oep es numérico
        if (oepNode.isInt() || oepNode.isLong()) {
            return oepNode.asInt();
        }

        // Caso 2: oep es texto
        if (oepNode.isTextual()) {
            String s = oepNode.asText();
            if (s == null) return null;

            // Extrae el primer bloque de 4 dígitos
            for (int i = 0; i <= s.length() - 4; i++) {
                char c0 = s.charAt(i);
                char c1 = s.charAt(i + 1);
                char c2 = s.charAt(i + 2);
                char c3 = s.charAt(i + 3);
                if (Character.isDigit(c0) && Character.isDigit(c1) && Character.isDigit(c2) && Character.isDigit(c3)) {
                    try {
                        return Integer.parseInt(s.substring(i, i + 4));
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
        }

        return null;
    }

    private String mapModalidad(String modalidad) {
        if (modalidad == null) return "Libre";
        return switch (modalidad) {
            case "promocion_interna" -> "Promoción interna";
            case "acceso_libre" -> "Libre";
            default -> "Libre";
        };
    }

    private String classifySource(String nombre) {
        String n = (nombre == null) ? "" : nombre.toLowerCase(Locale.ROOT);
        if (n.contains("convoc")) return "convocatoria";
        if (n.contains("cuestio") || n.contains("plantill")) return "cuestionarios_plantillas";
        return "seguimiento";
    }

    private String getMeta(JsonNode item, String key) {
        JsonNode meta = item.get("meta");
        if (meta == null || !meta.isObject()) return null;
        JsonNode v = meta.get(key);
        return (v != null && !v.isNull()) ? v.asText() : null;
    }

    private String text(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field).asText() : null;
    }


    /**
     * Devuelve un título "fiable" para aplicar reglas:
     * - Primero intenta item.titulo
     * - Si item.titulo está vacío o parece igual a item.opcion, intenta item.opcion (como fallback)
     * - Si sigue vacío, intenta meta["titulo"], meta["Título"], meta["Denominación"].
     *
     * Nota: En algunos feeds, "titulo" llega pisado por "opcion" o viceversa; esta función intenta
     * devolver el texto más útil sin romper compatibilidad.
     */
    private String getTituloEfectivo(JsonNode item) {
        String titulo = text(item, "titulo");
        String opcion = text(item, "opcion");

        // Si "titulo" está vacío, usa "opcion" como fallback
        if (titulo == null || titulo.isBlank()) {
            titulo = opcion;
        }

        // Si ambos existen y son idénticos, igualmente nos vale; si no, priorizamos "titulo"
        // (no hacemos nada aquí: ya estamos usando "titulo" si no está vacío).

        if (titulo == null || titulo.isBlank()) {
            String m1 = getMeta(item, "titulo");
            String m2 = getMeta(item, "Título");
            String m3 = getMeta(item, "Denominación");
            if (m1 != null && !m1.isBlank()) titulo = m1;
            else if (m2 != null && !m2.isBlank()) titulo = m2;
            else if (m3 != null && !m3.isBlank()) titulo = m3;
        }

        return titulo;
    }

    /**
     * REGLA OBLIGATORIA:
     * Si field_taxo_acceso = [{access:"Estabilización", parent:[{access:"Libre"}]}]
     * y existe el año base 2022 en field_taxo_oep/oeps, entonces se fuerza:
     *  - field_taxo_oep := [{ "oep":"2022-ESTABILIZACIÓN" }]
     *  - oeps := "2022-ESTABILIZACIÓN"
     *
     * Aplica incluso si ya existe también "2022-ESTABILIZACIÓN" (limpia el 2022 base).
     */
    private void enforce2022EstabilizacionIfNeeded(ObjectNode out, ArrayNode fieldTaxoAcceso) {
        if (out == null) return;
        if (!isAccesoEstabilizacionLibre(fieldTaxoAcceso)) return;

        // ¿Hay 2022 base en oeps?
        JsonNode oepsNode = out.get("oeps");
        String oeps = (oepsNode == null || oepsNode.isNull()) ? "" : oepsNode.asText();
        boolean has2022Base = containsOepToken(oeps, "2022");

        // ¿Hay 2022 base en field_taxo_oep?
        boolean arrayHas2022 = arrayContainsOep(out.get("field_taxo_oep"), "2022");

        if (!has2022Base && !arrayHas2022) return;

        // Override total: dejamos SOLO 2022-ESTABILIZACIÓN
        ArrayNode forced = mapper.createArrayNode();
        ObjectNode o = mapper.createObjectNode();
        o.put("oep", "2022-ESTABILIZACIÓN");
        forced.add(o);

        out.set("field_taxo_oep", forced);
        out.put("oeps", "2022-ESTABILIZACIÓN");
    }

    private boolean isAccesoEstabilizacionLibre(ArrayNode fieldTaxoAcceso) {
        if (fieldTaxoAcceso == null || fieldTaxoAcceso.isEmpty()) return false;

        JsonNode first = fieldTaxoAcceso.get(0);
        if (first == null || !first.isObject()) return false;

        String access = first.hasNonNull("access") ? first.get("access").asText() : null;
        if (!"Estabilización".equals(access)) return false;

        JsonNode parentArr = first.get("parent");
        if (parentArr == null || !parentArr.isArray() || parentArr.isEmpty()) return false;

        JsonNode p0 = parentArr.get(0);
        if (p0 == null || !p0.isObject()) return false;

        String parentAccess = p0.hasNonNull("access") ? p0.get("access").asText() : null;
        return "Libre".equals(parentAccess);
    }

    private boolean containsOepToken(String oeps, String token) {
        if (oeps == null || token == null) return false;
        for (String part : oeps.split(",")) {
            if (part.trim().equals(token)) return true;
        }
        return false;
    }

    private boolean arrayContainsOep(JsonNode fieldTaxoOep, String token) {
        if (fieldTaxoOep == null || !fieldTaxoOep.isArray() || token == null) return false;
        for (JsonNode n : fieldTaxoOep) {
            if (n != null && n.hasNonNull("oep") && token.equals(n.get("oep").asText())) return true;
        }
        return false;
    }

    private static final String ACCESO_CONCURSO_OPOSICION = "(Estabilización - Sistema concurso-oposición)";
    private static final String ACCESO_CONCURSO = "(Estabilización - Sistema Concurso)";

    /**
     * Devuelve el literal exacto de acceso si aparece dentro del título.
     * Solo se aceptan estos dos valores:
     *  - "(Estabilización - Sistema concurso-oposición)"
     *  - "(Estabilización - Sistema Concurso)"
     *
     * Si no aparece ninguno, devuelve null.
     */
    private String extractAccesoFromTitulo(String titulo) {
        if (titulo == null || titulo.isBlank()) return null;

        // Prioridad: concurso-oposición (por si algún título llegase a contener ambas cadenas)
        if (titulo.contains(ACCESO_CONCURSO_OPOSICION)) return ACCESO_CONCURSO_OPOSICION;
        if (titulo.contains(ACCESO_CONCURSO)) return ACCESO_CONCURSO;

        return null;
    }

    private boolean containsIgnoreCase(String s, String needle) {
        if (s == null || needle == null) return false;
        return s.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    private boolean startsWithIgnoreCase(String s, String prefix) {
        if (s == null || prefix == null) return false;
        return s.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT));
    }

    // ----------------- MAIN (soporta --debug en una sola línea) -----------------

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Uso: [--debug] <input.json> <output.json> [startNid]");
            System.exit(2);
        }

        boolean debug = false;
        int i = 0;

        if ("--debug".equals(args[0])) {
            debug = true;
            i = 1;
        }

        if (args.length - i < 2) {
            System.err.println("Faltan argumentos. Uso: [--debug] <input.json> <output.json> [startNid]");
            System.exit(2);
        }

        String inputPath = args[i];
        String outputPath = args[i + 1];

        long startNid = 1L;
        if (args.length - i >= 3) {
            try {
                startNid = Long.parseLong(args[i + 2]);
            } catch (NumberFormatException ignored) {
            }
        }

        if (debug) {
            System.out.println("DEBUG ON");
            System.out.println("Input   : " + inputPath);
            System.out.println("Output  : " + outputPath);
            System.out.println("startNid: " + startNid);
        }

        t8_ws45tojsonParaAdd transformer = new t8_ws45tojsonParaAdd();

        Path in = Path.of(inputPath);
        Path out = Path.of(outputPath);

        Path parent = out.getParent();
        if (parent != null) Files.createDirectories(parent);

        ArrayNode result;
        try (InputStream is = Files.newInputStream(in)) {
            result = transformer.transform(is, startNid);
        }

        transformer.mapper.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), result);

        // --------- NUEVO: resumen en stdout ----------
        printSummary(result);

        if (debug) System.out.println("Registros generados: " + result.size());
        System.out.println("OK");
    }

    
/**
 * Imprime:
 * - total items del json (output)
 * - dos bloques de agrupación:
 *   1) tipopersonal=funcionario, agrupado por oeps + access + parentAccess
 *   2) tipopersonal=laboral, agrupado por oeps + access + parentAccess
 */
private static void printSummary(ArrayNode result) {
    int total = (result == null) ? 0 : result.size();
    System.out.println("TOTAL items (output): " + total);

    printGroupForTipoPersonal(result, "funcionario", "FUNCIONARIO");
    printGroupForTipoPersonal(result, "laboral", "LABORAL");
}

private static void printGroupForTipoPersonal(ArrayNode result, String tipo, String title) {
    Map<String, Integer> grouped = new LinkedHashMap<>();

    if (result != null) {
        for (JsonNode n : result) {
            if (n == null || !n.isObject()) continue;

            String tipoPersonal = n.hasNonNull("tipopersonal") ? n.get("tipopersonal").asText() : null;
            if (tipoPersonal == null || !tipo.equalsIgnoreCase(tipoPersonal)) {
                continue;
            }

            String oeps = n.hasNonNull("oeps") ? n.get("oeps").asText() : "null";

            AccesoPair accesoPair = readAccesoPair(n);
            String access = accesoPair.access;
            String parentAccess = accesoPair.parentAccess;

            String key = oeps + ", " + access + ", " + parentAccess;
            grouped.put(key, grouped.getOrDefault(key, 0) + 1);
        }
    }

    System.out.println();
    System.out.println("==== " + title + " ====");

    int subtotal = grouped.values().stream().mapToInt(Integer::intValue).sum();
    System.out.println("Subtotal " + title + ": " + subtotal);

    if (grouped.isEmpty()) {
        System.out.println("(sin items)");
        return;
    }

    // Opcional: ordenamos por número de items desc y luego por la clave asc
    List<Map.Entry<String, Integer>> sorted = grouped.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                    .thenComparing(Map.Entry::getKey))
            .collect(Collectors.toList());

    System.out.println("AGRUPACIÓN por oeps, access y parentAccess:");
    for (Map.Entry<String, Integer> e : sorted) {
        System.out.println(e.getKey() + ", " + e.getValue() + " items");
    }
}

private static class AccesoPair {
    final String access;
    final String parentAccess;

    AccesoPair(String access, String parentAccess) {
        this.access = access;
        this.parentAccess = parentAccess;
    }
}

private static AccesoPair readAccesoPair(JsonNode n) {
    String access = "null";
    String parentAccess = "null";

    JsonNode fta = n.get("field_taxo_acceso");
    if (fta != null && fta.isArray() && fta.size() > 0) {
        JsonNode first = fta.get(0);
        if (first != null && first.isObject()) {
            if (first.hasNonNull("access")) {
                access = first.get("access").asText();
            }
            JsonNode parentArr = first.get("parent");
            if (parentArr != null && parentArr.isArray() && parentArr.size() > 0) {
                JsonNode p0 = parentArr.get(0);
                if (p0 != null && p0.isObject() && p0.hasNonNull("access")) {
                    parentAccess = p0.get("access").asText();
                }
            }
        }
    }

    return new AccesoPair(access, parentAccess);
}


}
package pepjson;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class t11_UpdateFieldTaxoEstadoStatus {

    private static final Map<String, String> STATUS_MAP = new HashMap<>();
    static {
        // ORIGINAL -> NUEVO
        STATUS_MAP.put("Adjudicación de destinos", "Listado personas adjudicatarias");
        STATUS_MAP.put("Adjudicación de destinos.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Aprobación listado definitivo complementario y destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Convocatoria.", "Convocatoria");
        STATUS_MAP.put("Destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Lista definitiva de seleccionados/as y destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Lista definitiva personas seleccionadas y destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado complementario definitivo de personas aprobadas con plaza", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado complementario provisional de personas aprobadas con plaza", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo de personas aspirantes seleccionadas con destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo de personas aspirantes seleccionadas y listado complementario.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo de personas seleccionadas y destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo de personas seleccionadas.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo personas seleccionadas y adjudicación destinos.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo y complementario de personas aspirantes seleccionadas.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado definitivo y destinos adjudicados.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Listado provisional de personas aspirantes seleccionadas.", "Listado provisional de personas adjudicatarias");
        STATUS_MAP.put("Listado provisional de personas seleccionadas.", "Listado provisional de personas adjudicatarias");
        STATUS_MAP.put("Listados definitivos admitidos/as y excluidos/as", "Listado provisional de personas admitidas y excluidas");
        STATUS_MAP.put("Nombramiento personal funcionario de integrantes en listado complementario.", "Listado definitivo de personas adjudicatarias");
        STATUS_MAP.put("Nombramiento personal funcionario.", "Proceso selectivo finalizado");
        STATUS_MAP.put("Nombramiento.", "Proceso selectivo finalizado");
        STATUS_MAP.put("Nombramientos", "Proceso selectivo finalizado");
        STATUS_MAP.put("Nombramientos.", "Proceso selectivo finalizado");
        STATUS_MAP.put("Oferta de plazas y petición de destino listado complementario.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de plazas y petición de destinos (relación complementaria).", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de plazas y petición de destinos lista complementaria.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de vacantes de personas seleccionadas y lista complementaria.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de vacantes listado complementario.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de vacantes y petición de destino personas aspirantes seleccionadas y relación complementaria.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de vacantes y petición de destinos personas seleccionadas y lista complementaria.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Oferta de vacantes.", "En plazo de presentación de petición de destino");
        STATUS_MAP.put("Personas seleccionadas y destinos adjudicados", "Listado provisional de personas adjudicatarias");
        STATUS_MAP.put("Plazo de presentación de solicitudes", "En plazo de presentación de solicitudes de participación");
        STATUS_MAP.put("Plazo de presentación de solicitudes.", "En plazo de presentación de solicitudes de participación");
        STATUS_MAP.put("Plazo presentación de solicitudes.", "En plazo de presentación de solicitudes de participación");
        STATUS_MAP.put("Presentación de Solicitudes", "En plazo de presentación de solicitudes de participación");
        STATUS_MAP.put("Presentación de solicitudes desde 01/02/2022 al 01/03/2022.", "En plazo de presentación de solicitudes de participación");
        STATUS_MAP.put("Publicación adjudicación de destinos", "Listado personas adjudicatarias");
        STATUS_MAP.put("Publicación de nombramientos", "Proceso selectivo finalizado");
        STATUS_MAP.put("Publicación listados complementarios.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Publicación listados de adjudicatarios.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Publicación listados definitivos admitidos y excluidos.", "Listado provisional de personas admitidas y excluidas");
        STATUS_MAP.put("Publicación listados provisionales cursos de habilitación.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Publicación listados provisionales de adjudicatarios.", "Listado provisional de personas admitidas y excluidas");
        STATUS_MAP.put("Publicación nombramiento funcionarios.", "Listado provisional de personas adjudicatarias");
        STATUS_MAP.put("Publicación nombramiento personal funcionario.", "Proceso selectivo finalizado");
        STATUS_MAP.put("Relación definitiva de personas aprobadas en el proceso selectivo", "Listado definitivo de personas que superan la oposición");
        STATUS_MAP.put("Relación definitiva de personas seleccionadas y destinos adjudicados.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Relación definitiva persona seleccionada y destino adjudicado.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Relación definitiva personas seleccionadas y destinos adjudicados", "Listado personas adjudicatarias");
        STATUS_MAP.put("Relación definitiva personas seleccionadas y destinos adjudicados.", "Listado personas adjudicatarias");
        STATUS_MAP.put("Sin solicitantes", "Sin solicitantes");
        STATUS_MAP.put("plazo de presentación de solicitudes", "En plazo de presentación de solicitudes de participación");
    }

    private static class Stats {
        long totalEstadoObjects = 0;
        long replacements = 0;
        final Map<String, Long> replacedByOriginal = new TreeMap<>();
        final Map<String, Long> unmappedStatuses = new TreeMap<>();

        long oepsWritten = 0;   // NUEVO: cuántos objetos recibieron "oeps"
        long oepsEmpty = 0;     // NUEVO: field_taxo_oep presente pero sin valores
    }

    public static void main(String[] args) throws IOException {
        boolean debug = false;
        int idx = 0;

        if (args.length > 0 && "--debug".equals(args[0])) {
            debug = true;
            idx = 1;
        }

        if (args.length - idx != 2) {
            System.err.println("Uso:");
            System.err.println("  java UpdateFieldTaxoEstadoStatus [--debug] <input.json> <output.json>");
            System.exit(2);
        }

        String input = args[idx];
        String output = args[idx + 1];

        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        mapper.configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, false);

        JsonNode root = mapper.readTree(new File(input));

        Stats stats = new Stats();
        processNode(root, stats);

        Path outPath = Path.of(output);
        if (outPath.getParent() != null) Files.createDirectories(outPath.getParent());
        mapper.writeValue(outPath.toFile(), root);

        if (debug) {
            System.out.println("Input : " + input);
            System.out.println("Output: " + output);

            System.out.println("\n--- field_taxo_estado ---");
            System.out.println("field_taxo_estado (objetos) procesados: " + stats.totalEstadoObjects);
            System.out.println("Reemplazos realizados: " + stats.replacements);

            if (!stats.replacedByOriginal.isEmpty()) {
                System.out.println("\nReemplazos por ORIGINAL:");
                for (Map.Entry<String, Long> e : stats.replacedByOriginal.entrySet()) {
                    System.out.println("  " + e.getKey() + " -> " + STATUS_MAP.get(e.getKey()) + " : " + e.getValue());
                }
            }

            if (!stats.unmappedStatuses.isEmpty()) {
                System.out.println("\nStatuses NO mapeados (encontrados):");
                for (Map.Entry<String, Long> e : stats.unmappedStatuses.entrySet()) {
                    System.out.println("  " + e.getKey() + " : " + e.getValue());
                }
            }

            System.out.println("\n--- field_taxo_oep -> oeps ---");
            System.out.println("Objetos con oeps escrito: " + stats.oepsWritten);
            System.out.println("Objetos con field_taxo_oep pero sin valores: " + stats.oepsEmpty);
        }
    }

    /**
     * Recorre el árbol buscando:
     * 1) field_taxo_estado: actualiza estadoObj.status (según tabla)
     * 2) field_taxo_oep: genera atributo "oeps" con concatenación "2018,2017"
     */
    private static void processNode(JsonNode node, Stats stats) {
        if (node == null) return;

        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;

            // 1) field_taxo_estado
            JsonNode estadoNode = obj.get("field_taxo_estado");
            if (estadoNode != null && estadoNode.isArray()) {
                processEstadoArray((ArrayNode) estadoNode, stats);
            }

            // 2) field_taxo_oep -> oeps
            JsonNode oepNode = obj.get("field_taxo_oep");
            if (oepNode != null && oepNode.isArray()) {
                writeOepsIfPossible(obj, (ArrayNode) oepNode, stats);
            }

            // seguir recorriendo para encontrar field_taxo_estado/field_taxo_oep anidados
            obj.fields().forEachRemaining(entry -> {
                String k = entry.getKey();
                if (!"field_taxo_estado".equals(k) && !"field_taxo_oep".equals(k)) {
                    processNode(entry.getValue(), stats);
                }
            });

        } else if (node.isArray()) {
            for (JsonNode child : node) processNode(child, stats);
        }
    }

    private static void processEstadoArray(ArrayNode arr, Stats stats) {
        for (JsonNode item : arr) {
            if (!item.isObject()) continue;

            ObjectNode estadoObj = (ObjectNode) item;
            stats.totalEstadoObjects++;

            JsonNode statusNode = estadoObj.get("status");
            if (statusNode == null || !statusNode.isTextual()) continue;

            String original = statusNode.asText();
            String replacement = mapStatus(original);

            if (replacement != null && !replacement.equals(original)) {
                estadoObj.put("status", replacement);
                stats.replacements++;
                stats.replacedByOriginal.merge(original, 1L, Long::sum);
            } else if (replacement == null) {
                stats.unmappedStatuses.merge(original, 1L, Long::sum);
            }
        }
    }

    /**
     * Añade (o sobrescribe) el atributo "oeps" en el MISMO objeto que contiene "field_taxo_oep".
     * Orden: respeta el orden del array (ej: 2018,2017).
     */
    private static void writeOepsIfPossible(ObjectNode container, ArrayNode fieldTaxoOep, Stats stats) {
        List<String> values = new ArrayList<>();

        for (JsonNode item : fieldTaxoOep) {
            if (!item.isObject()) continue;
            JsonNode oep = item.get("oep");
            if (oep != null && oep.isTextual()) {
                String v = oep.asText().trim();
                if (!v.isEmpty()) values.add(v);
            }
        }

        if (values.isEmpty()) {
            stats.oepsEmpty++;
            return; // si prefieres escribirlo vacío: container.put("oeps", "");
        }

        String joined = String.join(",", values);

        // Para intentar que quede "al final", recreamos el ObjectNode con orden de inserción.
        // Jackson suele preservar el orden: al crear uno nuevo y copiar, nos aseguramos de que "oeps" sea el último.
        ObjectNode reordered = container.objectNode();
        container.fields().forEachRemaining(e -> {
            if (!"oeps".equals(e.getKey())) reordered.set(e.getKey(), e.getValue());
        });
        reordered.put("oeps", joined);

        // sustituir contenido del container por reordered
        container.removeAll();
        reordered.fields().forEachRemaining(e -> container.set(e.getKey(), e.getValue()));

        stats.oepsWritten++;
    }

    /**
     * Devuelve el NUEVO status si existe mapeo.
     * Además de match exacto, intenta variantes mínimas (trim / quitar o añadir punto final),
     * SOLO si la variante existe en la tabla.
     */
    private static String mapStatus(String original) {
        if (original == null) return null;

        String v = STATUS_MAP.get(original);
        if (v != null) return v;

        String t = original.trim();
        v = STATUS_MAP.get(t);
        if (v != null) return v;

        if (t.endsWith(".")) {
            String noDot = t.substring(0, t.length() - 1);
            v = STATUS_MAP.get(noDot);
            if (v != null) return v;
        } else {
            String withDot = t + ".";
            v = STATUS_MAP.get(withDot);
            if (v != null) return v;
        }

        return null;
    }
}
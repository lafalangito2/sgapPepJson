package pepjson;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;

/**
 * t10_Ws45MonitoringDedup
 *
 * Limpia el array "monitoring" eliminando elementos duplicados por URI.
 *
 * Dedupe key:
 *  - si existe doc.uri => usa ese
 *  - si no, usa doc.field_link_doc_url.uri
 *
 * Se considera duplicado cuando la URI (trim) ya apareció antes en el MISMO array "monitoring"
 * del mismo elemento raíz (proceso).
 *
 * Estadísticas:
 *  - total de elementos monitoring antes/después
 *  - eliminados
 *  - nº de procesos con cambios
 *
 * Uso:
 *   java t10_Ws45MonitoringDedup [--debug /ruta/debug.json] input.json output.json
 */
public class t13_Ws45MonitoringDedup {

    public static void main(String[] args) throws Exception {
        Instant start = Instant.now();

        Args parsed = Args.parse(args);

        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, false);

        ArrayNode root = readArray(mapper, parsed.inputFile);

        Stats stats = new Stats(parsed.inputFile.getAbsolutePath(), parsed.outputFile.getAbsolutePath());
        DebugReport debug = (parsed.debugFile != null) ? new DebugReport() : null;

        stats.recordsTotal = root.size();

        for (JsonNode n : root) {
            if (n == null || !n.isObject()) continue;
            ObjectNode obj = (ObjectNode) n;
            boolean changed = dedupMonitoring(obj, stats, debug);
            if (changed) stats.recordsChanged++;
        }

        // Backup si existe output
        if (parsed.outputFile.exists()) {
            backupFile(parsed.outputFile.toPath());
        }
        mapper.writeValue(parsed.outputFile, root);

        Duration elapsed = Duration.between(start, Instant.now());
        stats.elapsedMs = elapsed.toMillis();

        // Consola
        System.out.println("======================================");
        System.out.println("   LIMPIEZA 'monitoring' (dedup uri)");
        System.out.println("======================================");
        System.out.println("Input                                 : " + stats.input);
        System.out.println("Output                                : " + stats.output);
        System.out.println("Procesos (elementos raíz)             : " + stats.recordsTotal);
        System.out.println("Procesos con monitoring array         : " + stats.recordsWithMonitoring);
        System.out.println("Procesos modificados                  : " + stats.recordsChanged);
        System.out.println("--------------------------------------");
        System.out.println("Monitoring docs (antes)               : " + stats.monitoringDocsBefore);
        System.out.println("Monitoring docs (después)             : " + stats.monitoringDocsAfter);
        System.out.println("Monitoring docs eliminados (dup uri)  : " + stats.monitoringDocsRemoved);
        System.out.println("Docs sin uri (no dedupe)              : " + stats.monitoringDocsWithoutUri);
        System.out.println("--------------------------------------");
        System.out.println("Elapsed ms                            : " + stats.elapsedMs);
        System.out.println("======================================");

        // Debug opcional
        if (parsed.debugFile != null) {
            ObjectNode dbg = mapper.createObjectNode();
            dbg.set("summary", stats.toJson(mapper));
            dbg.set("changedRecords", debug == null ? mapper.createArrayNode() : debug.changedRecords);
            mapper.writeValue(parsed.debugFile, dbg);
            System.out.println("Debug escrito en                      : " + parsed.debugFile.getAbsolutePath());
        }
    }

    // ===================== Core =====================

    private static boolean dedupMonitoring(ObjectNode process, Stats stats, DebugReport debug) {
        ArrayNode mon = asArray(process.get("monitoring"));
        if (mon == null) return false;

        stats.recordsWithMonitoring++;

        int before = mon.size();
        stats.monitoringDocsBefore += before;

        // Preservar orden: se queda el primer elemento que aparece con esa uri
        Set<String> seen = new LinkedHashSet<>();
        ArrayNode cleaned = process.arrayNode();

        boolean changed = false;
        List<String> removedUris = (debug != null) ? new ArrayList<>() : null;

        for (JsonNode doc : mon) {
            if (doc == null) {
                cleaned.addNull();
                continue;
            }

            String uri = extractUri(doc);
            if (isBlank(uri)) {
                stats.monitoringDocsWithoutUri++;
                cleaned.add(doc);
                continue;
            }

            String key = uri.trim();
            if (seen.contains(key)) {
                stats.monitoringDocsRemoved++;
                changed = true;
                if (removedUris != null) removedUris.add(key);
                continue;
            }

            seen.add(key);
            cleaned.add(doc);
        }

        int after = cleaned.size();
        stats.monitoringDocsAfter += after;

        if (changed) {
            process.set("monitoring", cleaned);

            if (debug != null) {
                ObjectNode r = JsonNodeFactory.instance.objectNode();
                r.put("nid", text(process.get("nid")));
                r.put("before", before);
                r.put("after", after);
                r.put("removed", before - after);
                if (removedUris != null) {
                    ArrayNode a = JsonNodeFactory.instance.arrayNode();
                    for (String u : removedUris) a.add(u);
                    r.set("removedUris", a);
                }
                debug.changedRecords.add(r);
            }
        }

        return changed;
    }

    private static String extractUri(JsonNode doc) {
        if (doc == null) return null;

        // 1) uri directo (si existiera)
        String uri = text(doc.get("uri"));
        if (!isBlank(uri)) return uri;

        // 2) uri típico en el dataset: field_link_doc_url.uri
        JsonNode fld = doc.get("field_link_doc_url");
        if (fld != null && fld.isObject()) {
            uri = text(fld.get("uri"));
            if (!isBlank(uri)) return uri;
        }

        return null;
    }

    // ===================== IO helpers =====================

    private static ArrayNode readArray(ObjectMapper mapper, File f) throws IOException {
        JsonNode root = mapper.readTree(f);
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("El JSON debe ser un array en: " + f.getAbsolutePath());
        }
        return (ArrayNode) root;
    }

    private static void backupFile(Path dest) throws IOException {
        Path bak = Path.of(dest.toString() + ".bak");
        Files.copy(dest, bak, StandardCopyOption.REPLACE_EXISTING);
    }

    // ===================== Node helpers =====================

    private static ArrayNode asArray(JsonNode n) {
        return (n != null && n.isArray()) ? (ArrayNode) n : null;
    }

    private static String text(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isTextual()) return n.asText();
        if (n.isNumber()) return n.asText();
        return n.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    // ===================== Args =====================

    private static class Args {
        final File inputFile;
        final File outputFile;
        final File debugFile;

        private Args(File inputFile, File outputFile, File debugFile) {
            this.inputFile = inputFile;
            this.outputFile = outputFile;
            this.debugFile = debugFile;
        }

        static Args parse(String[] args) {
            if (args == null || args.length < 2) {
                throw new IllegalArgumentException(
                        "Uso: java t10_Ws45MonitoringDedup [--debug /ruta/debug.json] input.json output.json");
            }

            File debug = null;
            List<String> positional = new ArrayList<>();

            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if ("--debug".equals(a)) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("--debug requiere ruta");
                    debug = new File(args[++i]);
                } else {
                    positional.add(a);
                }
            }

            if (positional.size() != 2) {
                throw new IllegalArgumentException(
                        "Uso: java t10_Ws45MonitoringDedup [--debug /ruta/debug.json] input.json output.json");
            }

            return new Args(new File(positional.get(0)), new File(positional.get(1)), debug);
        }
    }

    // ===================== Stats + Debug =====================

    private static class Stats {
        final String input;
        final String output;

        long recordsTotal = 0;
        long recordsWithMonitoring = 0;
        long recordsChanged = 0;

        long monitoringDocsBefore = 0;
        long monitoringDocsAfter = 0;
        long monitoringDocsRemoved = 0;
        long monitoringDocsWithoutUri = 0;

        long elapsedMs = 0;

        Stats(String input, String output) {
            this.input = input;
            this.output = output;
        }

        ObjectNode toJson(ObjectMapper mapper) {
            ObjectNode o = mapper.createObjectNode();
            o.put("input", input);
            o.put("output", output);
            o.put("recordsTotal", recordsTotal);
            o.put("recordsWithMonitoring", recordsWithMonitoring);
            o.put("recordsChanged", recordsChanged);
            o.put("monitoringDocsBefore", monitoringDocsBefore);
            o.put("monitoringDocsAfter", monitoringDocsAfter);
            o.put("monitoringDocsRemoved", monitoringDocsRemoved);
            o.put("monitoringDocsWithoutUri", monitoringDocsWithoutUri);
            o.put("elapsedMs", elapsedMs);
            return o;
        }
    }

    private static class DebugReport {
        final ArrayNode changedRecords = JsonNodeFactory.instance.arrayNode();
    }
}

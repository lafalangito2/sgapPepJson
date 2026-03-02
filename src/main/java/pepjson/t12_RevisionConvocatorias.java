package pepjson;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class t12_RevisionConvocatorias {

    public final ObjectMapper mapper;

    private static final String DEFAULT_INPUT =
            "/home/ojr001/desa/pepjson/output/s5_dataset-opendata-transEvoMonitoringCleanAddCuerpoEspConFASES.json";

    private static final String CALL_TITLE = "Publicación de la convocatoria";
    private static final String MONITORING_TITLE = "CONVOCATORIA";

    private static final String PREFIX_1 = "https://www.juntadeandalucia.es";
    private static final String PREFIX_2 = "http://www.iaap.junta-andalucia.es";

    public t12_RevisionConvocatorias() {
        this.mapper = new ObjectMapper(new JsonFactory().enable(JsonParser.Feature.ALLOW_COMMENTS));
    }

    // ----------------- Resultado con estadísticas -----------------

    public static class Result {
        public final ArrayNode data;
        public final Stats stats;

        public Result(ArrayNode data, Stats stats) {
            this.data = data;
            this.stats = stats;
        }
    }

    public static class Stats {
        public long total;
        public long initialMissingCall; // no existe call o call.uri vacío (en todos los entries)
        public long addedCall;          // de los anteriores, a cuántos se les añadió call
        public long notAddedCall;       // de los anteriores, a cuántos no se les pudo añadir call
        public final List<String> nidsStillMissingCall = new ArrayList<>(); // nids que quedaron sin call al final
    }

    /**
     * Recorre el array raíz y, para cada elemento:
     * - Si no existe "call" o su "uri" está vacío,
     * - Busca en "monitoring" un objeto con:
     *      title == "CONVOCATORIA" (exacto) y field_link_doc_url.uri con prefijo permitido
     * - Si lo encuentra, crea/reemplaza "call" con:
     *      [{ "title":"Publicación de la convocatoria", "uri":"<uri encontrada>" }]
     *
     * Devuelve el JSON transformado + estadísticas.
     */
    public Result transformWithStats(InputStream in) throws IOException {
        JsonNode root = mapper.readTree(in);
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("El JSON de entrada debe ser un ARRAY de objetos.");
        }

        Stats stats = new Stats();
        ArrayNode out = mapper.createArrayNode();

        int idx = 0;
        for (JsonNode item : root) {
            stats.total++;

            if (item == null || !item.isObject()) {
                // Lo copiamos tal cual si no es objeto
                out.add(item);
                // No podemos evaluar call/monitoring/nid
                stats.nidsStillMissingCall.add("(idx=" + idx + ", sin objeto/nid)");
                idx++;
                continue;
            }

            ObjectNode obj = (ObjectNode) item.deepCopy();

            boolean hadNonEmptyCallBefore = hasNonEmptyCallUri(obj);

            if (!hadNonEmptyCallBefore) {
                stats.initialMissingCall++;

                String uri = findConvocatoriaUriInMonitoring(obj);
                if (uri != null && !uri.isBlank()) {
                    obj.set("call", buildCall(uri.trim()));
                    stats.addedCall++;
                } else {
                    stats.notAddedCall++;
                }
            }

            // Lista final: quién se queda sin call (no existe o uri vacío)
            if (!hasNonEmptyCallUri(obj)) {
                String nid = text(obj, "nid");
                if (nid == null || nid.isBlank()) nid = "(idx=" + idx + ", sin nid)";
                stats.nidsStillMissingCall.add(nid.trim());
            }

            out.add(obj);
            idx++;
        }

        return new Result(out, stats);
    }

    public Result transformWithStats(Path inputPath) throws IOException {
        try (InputStream is = Files.newInputStream(inputPath)) {
            return transformWithStats(is);
        }
    }

    public Stats transformFile(Path inputPath, Path outputPath) throws IOException {
        Result r = transformWithStats(inputPath);

        Path parent = outputPath.getParent();
        if (parent != null) Files.createDirectories(parent);
        mapper.writerWithDefaultPrettyPrinter().writeValue(outputPath.toFile(), r.data);

        return r.stats;
    }

    // ----------------- Core logic -----------------

    private boolean hasNonEmptyCallUri(ObjectNode item) {
        JsonNode call = item.get("call");
        if (call == null || call.isNull() || !call.isArray() || call.size() == 0) return false;

        for (JsonNode c : call) {
            if (c == null || !c.isObject()) continue;
            JsonNode uriNode = c.get("uri");
            if (uriNode != null && !uriNode.isNull()) {
                String uri = uriNode.asText();
                if (uri != null && !uri.trim().isEmpty()) return true;
            }
        }
        return false;
    }

    private String findConvocatoriaUriInMonitoring(ObjectNode item) {
        JsonNode monitoring = item.get("monitoring");
        if (monitoring == null || monitoring.isNull() || !monitoring.isArray()) return null;

        for (JsonNode m : monitoring) {
            if (m == null || !m.isObject()) continue;

            String title = text(m, "title");
            if (!MONITORING_TITLE.equals(title)) continue;

            JsonNode fld = m.get("field_link_doc_url");
            if (fld == null || fld.isNull() || !fld.isObject()) continue;

            String uri = text(fld, "uri");
            if (uri == null) continue;

            uri = uri.trim();
            if (uri.isEmpty()) continue;

            if (uri.startsWith(PREFIX_1) || uri.startsWith(PREFIX_2)) {
                return uri;
            }
        }
        return null;
    }

    private ArrayNode buildCall(String uri) {
        ArrayNode arr = mapper.createArrayNode();
        ObjectNode callObj = mapper.createObjectNode();
        callObj.put("title", CALL_TITLE);
        callObj.put("uri", uri);
        arr.add(callObj);
        return arr;
    }

    // ----------------- Helpers -----------------

    private String text(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static String deriveOutputName(String input) {
        String suffix = ".revConvocatorias.json";
        if (input.toLowerCase(Locale.ROOT).endsWith(".json")) {
            return input.substring(0, input.length() - 5) + suffix;
        }
        return input + suffix;
    }

    private static void printStats(Stats s) {
        System.out.println("---- ESTADÍSTICAS ----");
        System.out.println("Total objetos: " + s.total);
        System.out.println("Sin call (o call.uri vacío) al inicio: " + s.initialMissingCall);
        System.out.println("A los que se les añadió call: " + s.addedCall);
        System.out.println("A los que NO se les pudo añadir call: " + s.notAddedCall);
        System.out.println("NIDs que se han quedado SIN call al final: " + s.nidsStillMissingCall.size());

        System.out.println("---- LISTADO NIDs SIN CALL ----");
        for (String nid : s.nidsStillMissingCall) {
            System.out.println(nid);
        }
    }

    // ----------------- MAIN -----------------

    /**
     * Uso:
     *   java t12_RevisionConvocatorias [input.json] [output.json]
     *
     * Si no pasas input, usa el DEFAULT_INPUT.
     * Si no pasas output, crea uno con sufijo: ".revConvocatorias.json"
     *
     * Imprime estadísticas y listado de NIDs sin call al final.
     */
    public static void main(String[] args) throws Exception {
        String in = (args.length >= 1 && args[0] != null && !args[0].isBlank()) ? args[0] : DEFAULT_INPUT;

        String out;
        if (args.length >= 2 && args[1] != null && !args[1].isBlank()) {
            out = args[1];
        } else {
            out = deriveOutputName(in);
        }

        t12_RevisionConvocatorias rev = new t12_RevisionConvocatorias();
        Stats stats = rev.transformFile(Path.of(in), Path.of(out));

        System.out.println("OK");
        System.out.println("Input : " + in);
        System.out.println("Output: " + out);

        printStats(stats);
    }
}
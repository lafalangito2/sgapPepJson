package pepjson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class t1_AddNidFromKey {

    // Captura el número entre "detalle" y "html"
    private static final Pattern NID_PATTERN = Pattern.compile("detalle(\\d+)html");

    public static void main(String[] rawArgs) throws Exception {
        String[] args = cleanArgs(rawArgs);

        boolean debug = false;
        List<String> positional = new ArrayList<>();

        for (String a : args) {
            if ("--debug".equalsIgnoreCase(a)) debug = true;
            else positional.add(a);
        }

        if (positional.size() < 2) {
            System.err.println("Uso: java AddNidFromKey [--debug] <input.json> <output.json>");
            System.exit(1);
        }

        String inputJson = positional.get(0);
        String outputJson = positional.get(1);

        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        // El JSON es: Map<String, Map<String,Object>>
        Map<String, Map<String, Object>> root = mapper.readValue(
                new File(inputJson),
                new TypeReference<Map<String, Map<String, Object>>>() {}
        );

        int total = 0;
        int added = 0;
        int skipped = 0;

        for (Map.Entry<String, Map<String, Object>> entry : root.entrySet()) {
            Map<String, Object> obj = entry.getValue();
            total++;

            Object keyObj = obj.get("key");
            if (keyObj == null) {
                skipped++;
                continue;
            }

            String key = String.valueOf(keyObj);
            String nid = extractNid(key);

            if (nid == null) {
                skipped++;
                continue;
            }

            // Añadimos el campo nid
            obj.put("nid", nid);
            added++;
        }

        // Crear carpeta destino si no existe
        File outFile = new File(outputJson);
        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        mapper.writerWithDefaultPrettyPrinter().writeValue(outFile, root);

        if (debug) {
            System.out.println("DEBUG: total registros = " + total);
            System.out.println("DEBUG: nid añadidos = " + added);
            System.out.println("DEBUG: registros sin nid = " + skipped);
        }

        System.out.println("OK. Generado: " + outputJson);
    }

    // --------------------
    // Helpers
    // --------------------

    private static String extractNid(String key) {
        Matcher m = NID_PATTERN.matcher(key);
        if (m.find()) return m.group(1);
        return null;
    }

    private static String[] cleanArgs(String[] raw) {
        List<String> cleaned = new ArrayList<>();
        for (String a : raw) {
            if (a == null) continue;
            String s = a.trim();
            if (s.isEmpty()) continue;
            if (s.equals("\\")) continue;
            cleaned.add(s);
        }
        return cleaned.toArray(new String[0]);
    }
}
